use std::collections::HashMap;
use std::fmt;
use std::sync::{Arc, RwLock};

use jiff::{SignedDuration, Timestamp};
use rand::rngs::OsRng;
use rand::RngCore;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use tokio::sync::broadcast;
use uuid::Uuid;

const CROCKFORD_ALPHABET: &[u8; 32] = b"0123456789ABCDEFGHJKMNPQRSTVWXYZ";
const JOIN_CODE_LEN: usize = 6;
const MAX_DISPLAY_NAME_CHARS: usize = 32;
const MAX_PARTICIPANTS: usize = 30;
const DEFAULT_EXCURSION_TTL_HOURS: i64 = 24;
const MAX_EXTENDED_EXCURSION_TTL_HOURS: i64 = 72;
const FAILED_JOIN_WINDOW_SECS: i64 = 60;
const MAX_FAILED_JOINS_PER_WINDOW: usize = 5;
const POSITION_TTL_SECS: i64 = 3_600;
const DISCONNECT_GRACE_SECS: i64 = 45 * 60;
const WS_POSITION_WINDOW_SECS: i64 = 10;
const MAX_POSITION_UPDATES_PER_WINDOW: usize = 10;
const BROADCAST_CAPACITY: usize = 128;

pub trait Clock: Send + Sync {
    fn now(&self) -> Timestamp;
}

#[derive(Debug, Default)]
pub struct SystemClock;

impl Clock for SystemClock {
    fn now(&self) -> Timestamp {
        Timestamp::now()
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum DomainError {
    InvalidDisplayName,
    InvalidPosition,
    ExcursionNotFound,
    ExcursionFull,
    RateLimited,
    Unauthorized,
    Forbidden,
}

impl DomainError {
    pub const fn code(&self) -> &'static str {
        match self {
            DomainError::InvalidDisplayName => "invalid_display_name",
            DomainError::InvalidPosition => "invalid_position",
            DomainError::ExcursionNotFound => "excursion_not_found",
            DomainError::ExcursionFull => "excursion_full",
            DomainError::RateLimited => "rate_limited",
            DomainError::Unauthorized => "unauthorized",
            DomainError::Forbidden => "forbidden",
        }
    }
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct ReapSummary {
    pub expired_excursions: usize,
    pub expired_participants: usize,
    pub expired_positions: usize,
}

#[derive(Clone)]
pub struct CreatedExcursion {
    pub excursion_id: Uuid,
    pub join_code: String,
    pub participant_id: Uuid,
    pub session_token: String,
    pub expires_at: Timestamp,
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
    pub expires_at: Timestamp,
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

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TargetKind {
    Participant,
    Tracker,
}

#[derive(Clone, Serialize)]
pub struct PositionView {
    pub target_id: Uuid,
    pub target_kind: TargetKind,
    pub lat: f64,
    pub lng: f64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub alt_m: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub heading_deg: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub accuracy_m: Option<f64>,
    pub recorded_at: Timestamp,
    pub server_received_at: Timestamp,
}

impl fmt::Debug for PositionView {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("PositionView")
            .field("target_id", &self.target_id)
            .field("target_kind", &self.target_kind)
            .field("lat", &"[REDACTED]")
            .field("lng", &"[REDACTED]")
            .field("alt_m", &"[REDACTED]")
            .field("server_received_at", &self.server_received_at)
            .finish()
    }
}

#[derive(Clone)]
pub struct PositionInput {
    pub lat: f64,
    pub lng: f64,
    pub alt_m: Option<f64>,
    pub heading_deg: Option<f64>,
    pub accuracy_m: Option<f64>,
    pub recorded_at: Timestamp,
}

impl PositionInput {
    fn validate(&self) -> Result<(), DomainError> {
        if !self.lat.is_finite() || !(-90.0..=90.0).contains(&self.lat) {
            return Err(DomainError::InvalidPosition);
        }
        if !self.lng.is_finite() || !(-180.0..=180.0).contains(&self.lng) {
            return Err(DomainError::InvalidPosition);
        }
        if let Some(alt) = self.alt_m {
            if !alt.is_finite() || !(-1_000.0..=20_000.0).contains(&alt) {
                return Err(DomainError::InvalidPosition);
            }
        }
        if let Some(heading) = self.heading_deg {
            if !heading.is_finite() || !(0.0..=360.0).contains(&heading) {
                return Err(DomainError::InvalidPosition);
            }
        }
        if let Some(acc) = self.accuracy_m {
            if !acc.is_finite() || acc < 0.0 {
                return Err(DomainError::InvalidPosition);
            }
        }
        Ok(())
    }
}

impl fmt::Debug for PositionInput {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("PositionInput")
            .field("lat", &"[REDACTED]")
            .field("lng", &"[REDACTED]")
            .field("alt_m", &"[REDACTED]")
            .field("recorded_at", &self.recorded_at)
            .finish()
    }
}

#[derive(Clone, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum ClientEvent {
    PositionUpdate {
        v: u8,
        lat: f64,
        lng: f64,
        #[serde(default)]
        alt_m: Option<f64>,
        #[serde(default)]
        heading_deg: Option<f64>,
        #[serde(default)]
        accuracy_m: Option<f64>,
        recorded_at: Timestamp,
    },
    SetPaused {
        v: u8,
        paused: bool,
    },
}

impl fmt::Debug for ClientEvent {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            ClientEvent::PositionUpdate { v, recorded_at, .. } => f
                .debug_struct("PositionUpdate")
                .field("v", v)
                .field("lat", &"[REDACTED]")
                .field("lng", &"[REDACTED]")
                .field("recorded_at", recorded_at)
                .finish(),
            ClientEvent::SetPaused { v, paused } => f
                .debug_struct("SetPaused")
                .field("v", v)
                .field("paused", paused)
                .finish(),
        }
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
        positions: Vec<PositionView>,
    },
    ParticipantJoined {
        v: u8,
        participant: ParticipantView,
    },
    ParticipantLeft {
        v: u8,
        participant_id: Uuid,
    },
    HostChanged {
        v: u8,
        host_participant_id: Uuid,
    },
    ExcursionEnded {
        v: u8,
        excursion_id: Uuid,
    },
    PositionBroadcast {
        v: u8,
        position: PositionView,
    },
    Error {
        v: u8,
        code: &'static str,
        message: &'static str,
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

    /// Parses and handles an inbound WebSocket text frame.
    /// Enforces the per-participant WS frame rate limit *before* parsing or bounds validation
    /// so malformed or invalid frames cannot bypass rate limiting.
    pub fn handle_client_text(&self, raw: &str) -> Option<ServerEvent> {
        if let Err(err) = self
            .store
            .check_ws_frame_rate(self.excursion_id, self.participant_id)
        {
            return Some(match err {
                DomainError::RateLimited => ServerEvent::Error {
                    v: 1,
                    code: err.code(),
                    message: "position update rate limit exceeded",
                },
                _ => ServerEvent::Error {
                    v: 1,
                    code: DomainError::ExcursionNotFound.code(),
                    message: "excursion is no longer active",
                },
            });
        }

        let Ok(event) = serde_json::from_str::<ClientEvent>(raw) else {
            return Some(ServerEvent::Error {
                v: 1,
                code: "invalid_message",
                message: "invalid client message",
            });
        };

        match event {
            ClientEvent::PositionUpdate {
                v,
                lat,
                lng,
                alt_m,
                heading_deg,
                accuracy_m,
                recorded_at,
            } => {
                if v != 1 {
                    return Some(ServerEvent::Error {
                        v: 1,
                        code: "invalid_position",
                        message: "unsupported protocol version",
                    });
                }
                let input = PositionInput {
                    lat,
                    lng,
                    alt_m,
                    heading_deg,
                    accuracy_m,
                    recorded_at,
                };
                match self
                    .store
                    .update_position(self.excursion_id, self.participant_id, input)
                {
                    Ok(()) => None,
                    Err(err @ DomainError::InvalidPosition) => Some(ServerEvent::Error {
                        v: 1,
                        code: err.code(),
                        message: "position coordinates or metadata are out of bounds",
                    }),
                    Err(_) => Some(ServerEvent::Error {
                        v: 1,
                        code: DomainError::ExcursionNotFound.code(),
                        message: "excursion is no longer active",
                    }),
                }
            }
            ClientEvent::SetPaused { v, paused } => {
                if v != 1 {
                    return Some(ServerEvent::Error {
                        v: 1,
                        code: "invalid_message",
                        message: "unsupported protocol version",
                    });
                }
                match self
                    .store
                    .set_paused(self.excursion_id, self.participant_id, paused)
                {
                    Ok(snapshot_opt) => snapshot_opt,
                    Err(_) => Some(ServerEvent::Error {
                        v: 1,
                        code: DomainError::ExcursionNotFound.code(),
                        message: "excursion is no longer active",
                    }),
                }
            }
        }
    }

    /// Returns the next event for this connection, starting with the initial `Snapshot`,
    /// filtering out self-echoed events and outbound `PositionBroadcast`s while paused,
    /// and resyncing with a fresh `Snapshot` if the broadcast channel lags.
    /// Cancel-safe for use inside `tokio::select!`.
    pub async fn next_event(&mut self) -> Option<ServerEvent> {
        if let Some(snapshot) = self.initial_snapshot.take() {
            return Some(snapshot);
        }

        loop {
            match self.rx.recv().await {
                Ok(ev) => {
                    if matches!(ev, ServerEvent::ExcursionEnded { .. }) {
                        return Some(ev);
                    }
                    if let ServerEvent::ParticipantLeft { participant_id, .. } = &ev {
                        if *participant_id == self.participant_id {
                            return None;
                        }
                    }
                    if should_skip_self_event(&ev, self.participant_id) {
                        continue;
                    }
                    match self
                        .store
                        .participant_membership(self.excursion_id, self.participant_id)
                    {
                        MembershipState::Removed => return None,
                        MembershipState::Paused
                            if matches!(ev, ServerEvent::PositionBroadcast { .. }) =>
                        {
                            continue;
                        }
                        _ => {}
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

impl Drop for WsConnectionHandle {
    fn drop(&mut self) {
        self.store
            .disconnect_ws(self.excursion_id, self.participant_id);
    }
}

fn should_skip_self_event(event: &ServerEvent, self_id: Uuid) -> bool {
    matches!(
        event,
        ServerEvent::ParticipantJoined { participant, .. } if participant.participant_id == self_id
    ) || matches!(
        event,
        ServerEvent::PositionBroadcast { position, .. } if position.target_id == self_id
    )
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum MembershipState {
    Active,
    Paused,
    Removed,
}

struct ParticipantRecord {
    id: Uuid,
    display_name: String,
    token_hash: [u8; 32],
    is_paused: bool,
    joined_at: Timestamp,
    active_connections: usize,
    disconnected_at: Option<Timestamp>,
    position_update_timestamps: Vec<Timestamp>,
}

impl ParticipantRecord {
    fn is_grace_expired(&self, now: Timestamp) -> bool {
        if self.active_connections > 0 {
            return false;
        }
        let Some(disconnected_at) = self.disconnected_at else {
            return false;
        };
        let cutoff = now
            .checked_sub(SignedDuration::from_secs(DISCONNECT_GRACE_SECS))
            .expect("valid disconnect grace cutoff");
        disconnected_at <= cutoff
    }
}

struct ExcursionRecord {
    id: Uuid,
    join_code: String,
    host_participant_id: Uuid,
    expires_at: Timestamp,
    participants: HashMap<Uuid, ParticipantRecord>,
    positions: HashMap<Uuid, PositionView>,
    tx: broadcast::Sender<ServerEvent>,
}

#[derive(Default)]
struct StoreInner {
    excursions: HashMap<Uuid, ExcursionRecord>,
    join_code_index: HashMap<String, Uuid>,
    failed_joins: HashMap<RateLimitKey, Vec<Timestamp>>,
    excursions_created_total: u64,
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

    pub fn excursion_counts(&self) -> (usize, u64) {
        let now = self.clock.now();
        let store = self.inner.read().expect("excursion store lock poisoned");
        let active = store
            .excursions
            .values()
            .filter(|excursion| now < excursion.expires_at)
            .count();
        (active, store.excursions_created_total)
    }

    pub fn create_excursion(&self, display_name: &str) -> Result<CreatedExcursion, DomainError> {
        let trimmed = validate_display_name(display_name)?;

        let now = self.clock.now();
        let expires_at = now
            .checked_add(SignedDuration::from_hours(DEFAULT_EXCURSION_TTL_HOURS))
            .expect("valid excursion expiry timestamp");
        let excursion_id = Uuid::new_v4();
        let participant_id = Uuid::new_v4();

        let (session_token, token_hash) = generate_session_token();

        let mut store = self.inner.write().expect("excursion store lock poisoned");
        let join_code = generate_unique_join_code(&store.join_code_index);

        let host = ParticipantRecord {
            id: participant_id,
            display_name: trimmed.to_string(),
            token_hash,
            is_paused: false,
            joined_at: now,
            active_connections: 0,
            disconnected_at: Some(now),
            position_update_timestamps: Vec::new(),
        };

        let mut participants = HashMap::new();
        participants.insert(participant_id, host);

        let (tx, _rx) = broadcast::channel(BROADCAST_CAPACITY);

        let record = ExcursionRecord {
            id: excursion_id,
            join_code: join_code.clone(),
            host_participant_id: participant_id,
            expires_at,
            participants,
            positions: HashMap::new(),
            tx,
        };

        store
            .join_code_index
            .insert(join_code.clone(), excursion_id);
        store.excursions.insert(excursion_id, record);
        store.excursions_created_total += 1;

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

        reconcile_expired_participants(excursion, now);
        if excursion.participants.is_empty() {
            let code = excursion.join_code.clone();
            store.excursions.remove(&excursion_id);
            store.join_code_index.remove(&code);
            record_failed_join(&mut store.failed_joins, client_key, now);
            return Err(DomainError::ExcursionNotFound);
        }

        if excursion.participants.len() >= MAX_PARTICIPANTS {
            return Err(DomainError::ExcursionFull);
        }

        let participant_id = Uuid::new_v4();
        let (session_token, token_hash) = generate_session_token();

        let participant = ParticipantRecord {
            id: participant_id,
            display_name: trimmed.to_string(),
            token_hash,
            is_paused: false,
            joined_at: now,
            active_connections: 0,
            disconnected_at: Some(now),
            position_update_timestamps: Vec::new(),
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

        let mut store = self.inner.write().expect("excursion store lock poisoned");
        let excursion = store
            .excursions
            .get_mut(&excursion_id)
            .ok_or(DomainError::ExcursionNotFound)?;

        if now >= excursion.expires_at {
            return Err(DomainError::ExcursionNotFound);
        }

        reconcile_expired_participants(excursion, now);
        if excursion.participants.is_empty() {
            let code = excursion.join_code.clone();
            store.excursions.remove(&excursion_id);
            store.join_code_index.remove(&code);
            return Err(DomainError::ExcursionNotFound);
        }

        let self_participant = excursion
            .participants
            .values_mut()
            .find(|p| constant_time_eq(&p.token_hash, &provided_hash))
            .ok_or(DomainError::Unauthorized)?;

        self_participant.active_connections += 1;
        self_participant.disconnected_at = None;
        let self_participant_id = self_participant.id;
        let rx = excursion.tx.subscribe();
        let snapshot = snapshot_for_excursion(excursion, self_participant_id, now);

        Ok(WsConnectionHandle {
            excursion_id,
            participant_id: self_participant_id,
            store: self.clone(),
            initial_snapshot: Some(snapshot),
            rx,
        })
    }

    fn disconnect_ws(&self, excursion_id: Uuid, participant_id: Uuid) {
        let now = self.clock.now();
        let Ok(mut store) = self.inner.write() else {
            return;
        };
        let Some(excursion) = store.excursions.get_mut(&excursion_id) else {
            return;
        };
        let Some(participant) = excursion.participants.get_mut(&participant_id) else {
            return;
        };
        participant.active_connections = participant.active_connections.saturating_sub(1);
        if participant.active_connections == 0 {
            participant.disconnected_at = Some(now);
        }
    }

    fn check_ws_frame_rate(
        &self,
        excursion_id: Uuid,
        participant_id: Uuid,
    ) -> Result<(), DomainError> {
        let now = self.clock.now();
        let mut store = self.inner.write().expect("excursion store lock poisoned");
        let excursion = store
            .excursions
            .get_mut(&excursion_id)
            .ok_or(DomainError::ExcursionNotFound)?;

        if now >= excursion.expires_at {
            return Err(DomainError::ExcursionNotFound);
        }

        let participant = excursion
            .participants
            .get_mut(&participant_id)
            .ok_or(DomainError::Unauthorized)?;

        let cutoff = now
            .checked_sub(SignedDuration::from_secs(WS_POSITION_WINDOW_SECS))
            .expect("valid rate limit cutoff");
        participant
            .position_update_timestamps
            .retain(|ts| *ts > cutoff);
        if participant.position_update_timestamps.len() >= MAX_POSITION_UPDATES_PER_WINDOW {
            return Err(DomainError::RateLimited);
        }
        participant.position_update_timestamps.push(now);
        Ok(())
    }

    fn participant_membership(&self, excursion_id: Uuid, participant_id: Uuid) -> MembershipState {
        let Ok(store) = self.inner.read() else {
            return MembershipState::Removed;
        };
        let Some(excursion) = store.excursions.get(&excursion_id) else {
            return MembershipState::Removed;
        };
        match excursion.participants.get(&participant_id) {
            None => MembershipState::Removed,
            Some(p) if p.is_paused => MembershipState::Paused,
            Some(_) => MembershipState::Active,
        }
    }

    fn set_paused(
        &self,
        excursion_id: Uuid,
        participant_id: Uuid,
        paused: bool,
    ) -> Result<Option<ServerEvent>, DomainError> {
        let now = self.clock.now();
        let mut store = self.inner.write().expect("excursion store lock poisoned");
        let excursion = store
            .excursions
            .get_mut(&excursion_id)
            .ok_or(DomainError::ExcursionNotFound)?;

        if now >= excursion.expires_at {
            return Err(DomainError::ExcursionNotFound);
        }

        let participant = excursion
            .participants
            .get_mut(&participant_id)
            .ok_or(DomainError::Unauthorized)?;
        participant.is_paused = paused;

        if paused {
            Ok(None)
        } else {
            Ok(Some(snapshot_for_excursion(excursion, participant_id, now)))
        }
    }

    fn update_position(
        &self,
        excursion_id: Uuid,
        participant_id: Uuid,
        input: PositionInput,
    ) -> Result<(), DomainError> {
        input.validate()?;
        let now = self.clock.now();

        let mut store = self.inner.write().expect("excursion store lock poisoned");
        let excursion = store
            .excursions
            .get_mut(&excursion_id)
            .ok_or(DomainError::ExcursionNotFound)?;

        if now >= excursion.expires_at {
            return Err(DomainError::ExcursionNotFound);
        }

        let participant = excursion
            .participants
            .get(&participant_id)
            .ok_or(DomainError::Unauthorized)?;

        if participant.is_paused {
            return Ok(());
        }

        let position = PositionView {
            target_id: participant_id,
            target_kind: TargetKind::Participant,
            lat: input.lat,
            lng: input.lng,
            alt_m: input.alt_m,
            heading_deg: input.heading_deg,
            accuracy_m: input.accuracy_m,
            recorded_at: input.recorded_at,
            server_received_at: now,
        };
        excursion.positions.insert(participant_id, position.clone());

        let _ = excursion
            .tx
            .send(ServerEvent::PositionBroadcast { v: 1, position });

        Ok(())
    }

    pub fn rotate_join_code(
        &self,
        excursion_id: Uuid,
        session_token: &str,
    ) -> Result<String, DomainError> {
        let provided_hash: [u8; 32] = Sha256::digest(session_token.as_bytes()).into();
        let now = self.clock.now();

        let mut store = self.inner.write().expect("excursion store lock poisoned");
        let old_code = {
            let (excursion, _) =
                authorize_excursion_mut(&mut store, excursion_id, &provided_hash, now, true)?;
            excursion.join_code.clone()
        };

        let new_code = generate_unique_join_code(&store.join_code_index);
        store.join_code_index.remove(&old_code);
        store.join_code_index.insert(new_code.clone(), excursion_id);
        if let Some(excursion) = store.excursions.get_mut(&excursion_id) {
            excursion.join_code = new_code.clone();
        }
        Ok(new_code)
    }

    pub fn extend_excursion(
        &self,
        excursion_id: Uuid,
        session_token: &str,
    ) -> Result<Timestamp, DomainError> {
        let provided_hash: [u8; 32] = Sha256::digest(session_token.as_bytes()).into();
        let now = self.clock.now();

        let mut store = self.inner.write().expect("excursion store lock poisoned");
        let (excursion, _) =
            authorize_excursion_mut(&mut store, excursion_id, &provided_hash, now, true)?;

        let max_expires_at = now
            .checked_add(SignedDuration::from_hours(MAX_EXTENDED_EXCURSION_TTL_HOURS))
            .expect("valid max expiry timestamp");
        let proposed = excursion
            .expires_at
            .checked_add(SignedDuration::from_hours(DEFAULT_EXCURSION_TTL_HOURS))
            .expect("valid extended expiry timestamp");
        excursion.expires_at = proposed.min(max_expires_at);
        Ok(excursion.expires_at)
    }

    pub fn end_excursion(
        &self,
        excursion_id: Uuid,
        session_token: &str,
    ) -> Result<(), DomainError> {
        let provided_hash: [u8; 32] = Sha256::digest(session_token.as_bytes()).into();
        let now = self.clock.now();

        let mut store = self.inner.write().expect("excursion store lock poisoned");
        let join_code = {
            let (excursion, _) =
                authorize_excursion_mut(&mut store, excursion_id, &provided_hash, now, true)?;
            let _ = excursion.tx.send(ServerEvent::ExcursionEnded {
                v: 1,
                excursion_id,
            });
            excursion.join_code.clone()
        };

        store.join_code_index.remove(&join_code);
        store.excursions.remove(&excursion_id);
        Ok(())
    }

    pub fn leave_excursion(
        &self,
        excursion_id: Uuid,
        session_token: &str,
    ) -> Result<(), DomainError> {
        let provided_hash: [u8; 32] = Sha256::digest(session_token.as_bytes()).into();
        let now = self.clock.now();

        let mut store = self.inner.write().expect("excursion store lock poisoned");
        let remove_join_code = {
            let (excursion, caller) =
                authorize_excursion_mut(&mut store, excursion_id, &provided_hash, now, false)?;
            excursion.participants.remove(&caller);
            excursion.positions.remove(&caller);

            let _ = excursion.tx.send(ServerEvent::ParticipantLeft {
                v: 1,
                participant_id: caller,
            });

            if excursion.participants.is_empty() {
                Some(excursion.join_code.clone())
            } else {
                if excursion.host_participant_id == caller {
                    promote_earliest_host(excursion);
                }
                None
            }
        };

        if let Some(code) = remove_join_code {
            store.join_code_index.remove(&code);
            store.excursions.remove(&excursion_id);
        }
        Ok(())
    }

    pub fn reap_expired(&self) -> ReapSummary {
        let now = self.clock.now();
        let position_cutoff = now
            .checked_sub(SignedDuration::from_secs(POSITION_TTL_SECS))
            .expect("valid position cutoff");
        let failed_join_cutoff = now
            .checked_sub(SignedDuration::from_secs(FAILED_JOIN_WINDOW_SECS))
            .expect("valid failed join cutoff");

        let mut store = self.inner.write().expect("excursion store lock poisoned");
        let mut summary = ReapSummary::default();

        let mut excursions_to_remove: Vec<(Uuid, String)> = Vec::new();
        for (&excursion_id, excursion) in store.excursions.iter_mut() {
            if now >= excursion.expires_at {
                let _ = excursion.tx.send(ServerEvent::ExcursionEnded {
                    v: 1,
                    excursion_id,
                });
                excursions_to_remove.push((excursion_id, excursion.join_code.clone()));
                summary.expired_excursions += 1;
                continue;
            }

            summary.expired_participants += reconcile_expired_participants(excursion, now);

            if excursion.participants.is_empty() {
                excursions_to_remove.push((excursion_id, excursion.join_code.clone()));
                summary.expired_excursions += 1;
                continue;
            }

            let before_pos = excursion.positions.len();
            excursion
                .positions
                .retain(|_, pos| pos.server_received_at > position_cutoff);
            summary.expired_positions += before_pos - excursion.positions.len();
        }

        for (excursion_id, join_code) in excursions_to_remove {
            store.excursions.remove(&excursion_id);
            store.join_code_index.remove(&join_code);
        }

        store.failed_joins.retain(|_, entries| {
            entries.retain(|ts| *ts > failed_join_cutoff);
            !entries.is_empty()
        });

        summary
    }

    pub fn spawn_ttl_reaper(&self, interval: std::time::Duration) -> tokio::task::JoinHandle<()> {
        let store = self.clone();
        tokio::spawn(async move {
            let mut ticker = tokio::time::interval(interval);
            ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
            loop {
                ticker.tick().await;
                let summary = store.reap_expired();
                if summary.expired_excursions > 0
                    || summary.expired_participants > 0
                    || summary.expired_positions > 0
                {
                    tracing::debug!(
                        expired_excursions = summary.expired_excursions,
                        expired_participants = summary.expired_participants,
                        expired_positions = summary.expired_positions,
                        "reaped expired in-memory state"
                    );
                }
            }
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
        Some(snapshot_for_excursion(excursion, self_participant_id, now))
    }
}

fn authorize_excursion_mut<'a>(
    store: &'a mut StoreInner,
    excursion_id: Uuid,
    provided_hash: &[u8; 32],
    now: Timestamp,
    require_host: bool,
) -> Result<(&'a mut ExcursionRecord, Uuid), DomainError> {
    let is_empty_or_expired = {
        let excursion = store
            .excursions
            .get_mut(&excursion_id)
            .ok_or(DomainError::ExcursionNotFound)?;
        if now >= excursion.expires_at {
            true
        } else {
            reconcile_expired_participants(excursion, now);
            excursion.participants.is_empty()
        }
    };
    if is_empty_or_expired {
        if let Some(removed) = store.excursions.remove(&excursion_id) {
            store.join_code_index.remove(&removed.join_code);
        }
        return Err(DomainError::ExcursionNotFound);
    }

    let excursion = store
        .excursions
        .get_mut(&excursion_id)
        .expect("excursion verified above");
    let caller = authenticate_participant(excursion, provided_hash)?;
    if require_host && caller != excursion.host_participant_id {
        return Err(DomainError::Forbidden);
    }
    Ok((excursion, caller))
}

fn authenticate_participant(
    excursion: &ExcursionRecord,
    provided_hash: &[u8; 32],
) -> Result<Uuid, DomainError> {
    excursion
        .participants
        .values()
        .find(|p| constant_time_eq(&p.token_hash, provided_hash))
        .map(|p| p.id)
        .ok_or(DomainError::Unauthorized)
}

fn promote_earliest_host(excursion: &mut ExcursionRecord) {
    if let Some(new_host_id) = excursion
        .participants
        .values()
        .min_by_key(|p| (p.joined_at, p.id))
        .map(|p| p.id)
    {
        excursion.host_participant_id = new_host_id;
        let _ = excursion.tx.send(ServerEvent::HostChanged {
            v: 1,
            host_participant_id: new_host_id,
        });
    }
}

/// Evicts grace-expired Participants and their Positions, broadcasts `ParticipantLeft`,
/// and auto-promotes the earliest remaining Participant to Host if the Host was evicted.
fn reconcile_expired_participants(excursion: &mut ExcursionRecord, now: Timestamp) -> usize {
    let expired: Vec<Uuid> = excursion
        .participants
        .iter()
        .filter(|(_, p)| p.is_grace_expired(now))
        .map(|(id, _)| *id)
        .collect();
    for id in &expired {
        excursion.participants.remove(id);
        excursion.positions.remove(id);
        let _ = excursion.tx.send(ServerEvent::ParticipantLeft {
            v: 1,
            participant_id: *id,
        });
    }
    excursion.positions.retain(|target_id, pos| {
        pos.target_kind != TargetKind::Participant
            || excursion.participants.contains_key(target_id)
    });
    if !excursion.participants.is_empty()
        && !excursion
            .participants
            .contains_key(&excursion.host_participant_id)
    {
        promote_earliest_host(excursion);
    }
    expired.len()
}

fn snapshot_for_excursion(
    excursion: &ExcursionRecord,
    self_participant_id: Uuid,
    now: Timestamp,
) -> ServerEvent {
    let mut sorted: Vec<&ParticipantRecord> = excursion
        .participants
        .values()
        .filter(|p| !p.is_grace_expired(now))
        .collect();
    sorted.sort_by_key(|p| p.joined_at);

    let participants = sorted
        .into_iter()
        .map(|p| ParticipantView {
            participant_id: p.id,
            display_name: p.display_name.clone(),
            is_host: p.id == excursion.host_participant_id,
        })
        .collect();

    let recipient_paused = excursion
        .participants
        .get(&self_participant_id)
        .is_some_and(|p| p.is_paused);

    let positions: Vec<PositionView> = if recipient_paused {
        Vec::new()
    } else {
        let position_cutoff = now
            .checked_sub(SignedDuration::from_secs(POSITION_TTL_SECS))
            .expect("valid position cutoff");
        let mut out: Vec<PositionView> = excursion
            .positions
            .values()
            .filter(|pos| {
                pos.server_received_at > position_cutoff
                    && (pos.target_kind != TargetKind::Participant
                        || excursion
                            .participants
                            .get(&pos.target_id)
                            .is_some_and(|p| !p.is_grace_expired(now)))
            })
            .cloned()
            .collect();
        out.sort_by_key(|p| p.target_id);
        out
    };

    ServerEvent::Snapshot {
        v: 1,
        excursion_id: excursion.id,
        self_participant_id,
        participants,
        positions,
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
    failed_joins: &mut HashMap<RateLimitKey, Vec<Timestamp>>,
    client_key: RateLimitKey,
    now: Timestamp,
) -> bool {
    let cutoff = now
        .checked_sub(SignedDuration::from_secs(FAILED_JOIN_WINDOW_SECS))
        .expect("valid failed join cutoff");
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
    failed_joins: &mut HashMap<RateLimitKey, Vec<Timestamp>>,
    client_key: RateLimitKey,
    now: Timestamp,
) {
    let cutoff = now
        .checked_sub(SignedDuration::from_secs(FAILED_JOIN_WINDOW_SECS))
        .expect("valid failed join cutoff");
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
