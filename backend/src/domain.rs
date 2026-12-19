use std::collections::HashMap;
use std::fmt;
use std::sync::{Arc, RwLock};

use chrono::{DateTime, Duration, Utc};
use rand::rngs::OsRng;
use rand::RngCore;
use serde::Serialize;
use sha2::{Digest, Sha256};
use tokio::sync::broadcast;
use uuid::Uuid;

const CROCKFORD_ALPHABET: &[u8; 32] = b"0123456789ABCDEFGHJKMNPQRSTVWXYZ";
const JOIN_CODE_LEN: usize = 6;
const MAX_DISPLAY_NAME_CHARS: usize = 32;
const MAX_PARTICIPANTS: usize = 30;
const DEFAULT_EXCURSION_TTL_HOURS: i64 = 24;
const FAILED_JOIN_WINDOW_SECS: i64 = 60;
const MAX_FAILED_JOINS_PER_WINDOW: usize = 5;
const BROADCAST_CAPACITY: usize = 128;

pub trait Clock: Send + Sync {
    fn now(&self) -> DateTime<Utc>;
}

#[derive(Debug, Default)]
pub struct SystemClock;

impl Clock for SystemClock {
    fn now(&self) -> DateTime<Utc> {
        Utc::now()
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum DomainError {
    InvalidDisplayName,
    ExcursionNotFound,
    ExcursionFull,
    RateLimited,
    Unauthorized,
}

#[derive(Clone)]
pub struct CreatedExcursion {
    pub excursion_id: Uuid,
    pub join_code: String,
    pub participant_id: Uuid,
    pub session_token: String,
    pub expires_at: DateTime<Utc>,
}

impl fmt::Debug for CreatedExcursion {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("CreatedExcursion")
            .field("excursion_id", &self.excursion_id)
            .field("join_code", &self.join_code)
            .field("participant_id", &self.participant_id)
            .field("session_token", &"[REDACTED]")
            .field("expires_at", &self.expires_at)
            .finish()
    }
}

#[derive(Clone)]
pub struct JoinedExcursion {
    pub excursion_id: Uuid,
    pub participant_id: Uuid,
    pub session_token: String,
    pub expires_at: DateTime<Utc>,
}

impl fmt::Debug for JoinedExcursion {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("JoinedExcursion")
            .field("excursion_id", &self.excursion_id)
            .field("participant_id", &self.participant_id)
            .field("session_token", &"[REDACTED]")
            .field("expires_at", &self.expires_at)
            .finish()
    }
}

#[derive(Debug, Clone, Serialize)]
pub struct ParticipantView {
    pub participant_id: Uuid,
    pub display_name: String,
    pub is_host: bool,
}

#[derive(Debug, Clone, Serialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum ServerEvent {
    Snapshot {
        v: u8,
        excursion_id: Uuid,
        self_participant_id: Uuid,
        participants: Vec<ParticipantView>,
    },
    ParticipantJoined {
        v: u8,
        participant: ParticipantView,
    },
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct RateLimitKey([u8; 32]);

pub struct WsConnectionHandle {
    excursion_id: Uuid,
    participant_id: Uuid,
    store: ExcursionStore,
    initial_snapshot: Option<ServerEvent>,
    rx: broadcast::Receiver<ServerEvent>,
}

impl WsConnectionHandle {
    pub fn participant_id(&self) -> Uuid {
        self.participant_id
    }

    /// Returns the next event for this connection, starting with the initial `Snapshot`,
    /// filtering out self-echoed events, and resyncing with a fresh `Snapshot` if the
    /// broadcast channel lags. Cancel-safe for use inside `tokio::select!`.
    pub async fn next_event(&mut self) -> Option<ServerEvent> {
        if let Some(snapshot) = self.initial_snapshot.take() {
            return Some(snapshot);
        }

        loop {
            match self.rx.recv().await {
                Ok(ev) => {
                    if should_skip_self_event(&ev, self.participant_id) {
                        continue;
                    }
                    return Some(ev);
                }
                Err(broadcast::error::RecvError::Lagged(_)) => {
                    return self
                        .store
                        .build_snapshot(self.excursion_id, self.participant_id);
                }
                Err(broadcast::error::RecvError::Closed) => return None,
            }
        }
    }
}

fn should_skip_self_event(event: &ServerEvent, self_id: Uuid) -> bool {
    matches!(
        event,
        ServerEvent::ParticipantJoined { participant, .. } if participant.participant_id == self_id
    )
}

struct ParticipantRecord {
    id: Uuid,
    display_name: String,
    token_hash: [u8; 32],
    joined_at: DateTime<Utc>,
}

struct ExcursionRecord {
    id: Uuid,
    host_participant_id: Uuid,
    expires_at: DateTime<Utc>,
    participants: HashMap<Uuid, ParticipantRecord>,
    tx: broadcast::Sender<ServerEvent>,
}

#[derive(Default)]
struct StoreInner {
    excursions: HashMap<Uuid, ExcursionRecord>,
    join_code_index: HashMap<String, Uuid>,
    failed_joins: HashMap<RateLimitKey, Vec<DateTime<Utc>>>,
}

#[derive(Clone)]
pub struct ExcursionStore {
    inner: Arc<RwLock<StoreInner>>,
    clock: Arc<dyn Clock>,
    rate_limit_salt: [u8; 32],
}

impl Default for ExcursionStore {
    fn default() -> Self {
        Self::new()
    }
}

impl ExcursionStore {
    pub fn new() -> Self {
        Self::with_clock(Arc::new(SystemClock))
    }

    pub fn with_clock(clock: Arc<dyn Clock>) -> Self {
        let mut rate_limit_salt = [0u8; 32];
        OsRng.fill_bytes(&mut rate_limit_salt);
        Self {
            inner: Arc::new(RwLock::new(StoreInner::default())),
            clock,
            rate_limit_salt,
        }
    }

    pub fn rate_limit_key(&self, raw_client_id: &str) -> RateLimitKey {
        let mut hasher = Sha256::new();
        hasher.update(self.rate_limit_salt);
        hasher.update(raw_client_id.as_bytes());
        RateLimitKey(hasher.finalize().into())
    }

    pub fn create_excursion(&self, display_name: &str) -> Result<CreatedExcursion, DomainError> {
        let trimmed = validate_display_name(display_name)?;

        let now = self.clock.now();
        let expires_at = now + Duration::hours(DEFAULT_EXCURSION_TTL_HOURS);
        let excursion_id = Uuid::new_v4();
        let participant_id = Uuid::new_v4();

        let (session_token, token_hash) = generate_session_token();

        let mut store = self.inner.write().expect("excursion store lock poisoned");
        let join_code = generate_unique_join_code(&store.join_code_index);

        let host = ParticipantRecord {
            id: participant_id,
            display_name: trimmed.to_string(),
            token_hash,
            joined_at: now,
        };

        let mut participants = HashMap::new();
        participants.insert(participant_id, host);

        let (tx, _rx) = broadcast::channel(BROADCAST_CAPACITY);

        let record = ExcursionRecord {
            id: excursion_id,
            host_participant_id: participant_id,
            expires_at,
            participants,
            tx,
        };

        store
            .join_code_index
            .insert(join_code.clone(), excursion_id);
        store.excursions.insert(excursion_id, record);

        Ok(CreatedExcursion {
            excursion_id,
            join_code,
            participant_id,
            session_token,
            expires_at,
        })
    }

    pub fn join_excursion(
        &self,
        join_code: &str,
        display_name: &str,
        client_key: RateLimitKey,
    ) -> Result<JoinedExcursion, DomainError> {
        let trimmed = validate_display_name(display_name)?;
        let now = self.clock.now();

        let mut store = self.inner.write().expect("excursion store lock poisoned");

        // Enforce per-IP failed-join rate limit before revealing whether a code exists.
        if is_rate_limited(&mut store.failed_joins, client_key, now) {
            return Err(DomainError::RateLimited);
        }

        let Some(normalized_code) = normalize_join_code(join_code) else {
            record_failed_join(&mut store.failed_joins, client_key, now);
            return Err(DomainError::ExcursionNotFound);
        };

        let Some(&excursion_id) = store.join_code_index.get(&normalized_code) else {
            record_failed_join(&mut store.failed_joins, client_key, now);
            return Err(DomainError::ExcursionNotFound);
        };

        let is_expired = match store.excursions.get(&excursion_id) {
            Some(excursion) => now >= excursion.expires_at,
            None => true,
        };
        if is_expired {
            record_failed_join(&mut store.failed_joins, client_key, now);
            return Err(DomainError::ExcursionNotFound);
        }

        let excursion = store
            .excursions
            .get_mut(&excursion_id)
            .expect("excursion checked above");

        if excursion.participants.len() >= MAX_PARTICIPANTS {
            return Err(DomainError::ExcursionFull);
        }

        let participant_id = Uuid::new_v4();
        let (session_token, token_hash) = generate_session_token();

        let participant = ParticipantRecord {
            id: participant_id,
            display_name: trimmed.to_string(),
            token_hash,
            joined_at: now,
        };
        excursion.participants.insert(participant_id, participant);

        let _ = excursion.tx.send(ServerEvent::ParticipantJoined {
            v: 1,
            participant: ParticipantView {
                participant_id,
                display_name: trimmed.to_string(),
                is_host: false,
            },
        });

        Ok(JoinedExcursion {
            excursion_id,
            participant_id,
            session_token,
            expires_at: excursion.expires_at,
        })
    }

    pub fn connect_ws(
        &self,
        excursion_id: Uuid,
        session_token: &str,
    ) -> Result<WsConnectionHandle, DomainError> {
        let provided_hash: [u8; 32] = Sha256::digest(session_token.as_bytes()).into();
        let now = self.clock.now();

        let store = self.inner.read().expect("excursion store lock poisoned");
        let excursion = store
            .excursions
            .get(&excursion_id)
            .ok_or(DomainError::ExcursionNotFound)?;

        if now >= excursion.expires_at {
            return Err(DomainError::ExcursionNotFound);
        }

        let self_participant = excursion
            .participants
            .values()
            .find(|p| constant_time_eq(&p.token_hash, &provided_hash))
            .ok_or(DomainError::Unauthorized)?;

        let self_participant_id = self_participant.id;
        let rx = excursion.tx.subscribe();
        let snapshot = snapshot_for_excursion(excursion, self_participant_id);

        Ok(WsConnectionHandle {
            excursion_id,
            participant_id: self_participant_id,
            store: self.clone(),
            initial_snapshot: Some(snapshot),
            rx,
        })
    }

    fn build_snapshot(&self, excursion_id: Uuid, self_participant_id: Uuid) -> Option<ServerEvent> {
        let now = self.clock.now();
        let store = self.inner.read().expect("excursion store lock poisoned");
        let excursion = store.excursions.get(&excursion_id)?;
        if now >= excursion.expires_at || !excursion.participants.contains_key(&self_participant_id)
        {
            return None;
        }
        Some(snapshot_for_excursion(excursion, self_participant_id))
    }
}

fn snapshot_for_excursion(excursion: &ExcursionRecord, self_participant_id: Uuid) -> ServerEvent {
    let mut sorted: Vec<&ParticipantRecord> = excursion.participants.values().collect();
    sorted.sort_by_key(|p| p.joined_at);

    let participants = sorted
        .into_iter()
        .map(|p| ParticipantView {
            participant_id: p.id,
            display_name: p.display_name.clone(),
            is_host: p.id == excursion.host_participant_id,
        })
        .collect();

    ServerEvent::Snapshot {
        v: 1,
        excursion_id: excursion.id,
        self_participant_id,
        participants,
    }
}

fn validate_display_name(raw: &str) -> Result<&str, DomainError> {
    let trimmed = raw.trim();
    if trimmed.is_empty() || trimmed.chars().count() > MAX_DISPLAY_NAME_CHARS {
        Err(DomainError::InvalidDisplayName)
    } else {
        Ok(trimmed)
    }
}

fn normalize_join_code(raw: &str) -> Option<String> {
    let mut out = String::with_capacity(JOIN_CODE_LEN);
    for ch in raw.chars() {
        if ch == '-' || ch.is_whitespace() {
            continue;
        }
        let upper = ch.to_ascii_uppercase();
        let mapped = match upper {
            'I' | 'L' => '1',
            'O' => '0',
            c if c.is_ascii() && CROCKFORD_ALPHABET.contains(&(c as u8)) => c,
            _ => return None,
        };
        out.push(mapped);
    }
    if out.len() == JOIN_CODE_LEN {
        Some(out)
    } else {
        None
    }
}

fn is_rate_limited(
    failed_joins: &mut HashMap<RateLimitKey, Vec<DateTime<Utc>>>,
    client_key: RateLimitKey,
    now: DateTime<Utc>,
) -> bool {
    let cutoff = now - Duration::seconds(FAILED_JOIN_WINDOW_SECS);
    let limited = if let Some(entries) = failed_joins.get_mut(&client_key) {
        entries.retain(|ts| *ts > cutoff);
        entries.len() >= MAX_FAILED_JOINS_PER_WINDOW
    } else {
        return false;
    };

    if failed_joins.get(&client_key).is_some_and(Vec::is_empty) {
        failed_joins.remove(&client_key);
    }
    limited
}

fn record_failed_join(
    failed_joins: &mut HashMap<RateLimitKey, Vec<DateTime<Utc>>>,
    client_key: RateLimitKey,
    now: DateTime<Utc>,
) {
    let cutoff = now - Duration::seconds(FAILED_JOIN_WINDOW_SECS);
    failed_joins.retain(|_, entries| {
        entries.retain(|ts| *ts > cutoff);
        !entries.is_empty()
    });
    failed_joins.entry(client_key).or_default().push(now);
}

fn constant_time_eq(a: &[u8; 32], b: &[u8; 32]) -> bool {
    let mut diff = 0u8;
    for (x, y) in a.iter().zip(b.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

fn generate_unique_join_code(existing: &HashMap<String, Uuid>) -> String {
    loop {
        let mut bytes = [0u8; JOIN_CODE_LEN];
        OsRng.fill_bytes(&mut bytes);
        let code: String = bytes
            .iter()
            .map(|b| CROCKFORD_ALPHABET[(b & 0x1F) as usize] as char)
            .collect();
        if !existing.contains_key(&code) {
            return code;
        }
    }
}

fn generate_session_token() -> (String, [u8; 32]) {
    let mut raw = [0u8; 32];
    OsRng.fill_bytes(&mut raw);
    let token = encode_hex(&raw);
    let hash: [u8; 32] = Sha256::digest(token.as_bytes()).into();
    (token, hash)
}

fn encode_hex(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        out.push(HEX[(b >> 4) as usize] as char);
        out.push(HEX[(b & 0x0F) as usize] as char);
    }
    out
}
