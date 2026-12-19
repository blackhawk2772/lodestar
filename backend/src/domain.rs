use std::collections::HashMap;
use std::fmt;
use std::sync::{Arc, RwLock};

use chrono::{DateTime, Duration, Utc};
use rand::rngs::OsRng;
use rand::RngCore;
use sha2::{Digest, Sha256};
use uuid::Uuid;

const CROCKFORD_ALPHABET: &[u8; 32] = b"0123456789ABCDEFGHJKMNPQRSTVWXYZ";
const JOIN_CODE_LEN: usize = 6;
const MAX_DISPLAY_NAME_CHARS: usize = 32;
const DEFAULT_EXCURSION_TTL_HOURS: i64 = 24;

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

struct ParticipantRecord {
    _display_name: String,
    _token_hash: [u8; 32],
}

struct ExcursionRecord {
    _join_code: String,
    _expires_at: DateTime<Utc>,
    _participants: HashMap<Uuid, ParticipantRecord>,
}

#[derive(Default)]
struct StoreInner {
    excursions: HashMap<Uuid, ExcursionRecord>,
    join_code_index: HashMap<String, Uuid>,
}

#[derive(Clone)]
pub struct ExcursionStore {
    inner: Arc<RwLock<StoreInner>>,
    clock: Arc<dyn Clock>,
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
        Self {
            inner: Arc::new(RwLock::new(StoreInner::default())),
            clock,
        }
    }

    pub fn create_excursion(&self, display_name: &str) -> Result<CreatedExcursion, DomainError> {
        let trimmed = display_name.trim();
        if trimmed.is_empty() || trimmed.chars().count() > MAX_DISPLAY_NAME_CHARS {
            return Err(DomainError::InvalidDisplayName);
        }

        let now = self.clock.now();
        let expires_at = now + Duration::hours(DEFAULT_EXCURSION_TTL_HOURS);
        let excursion_id = Uuid::new_v4();
        let participant_id = Uuid::new_v4();

        let (session_token, token_hash) = generate_session_token();

        let mut store = self.inner.write().expect("excursion store lock poisoned");
        let join_code = generate_unique_join_code(&store.join_code_index);

        let host = ParticipantRecord {
            _display_name: trimmed.to_string(),
            _token_hash: token_hash,
        };

        let mut participants = HashMap::new();
        participants.insert(participant_id, host);

        let record = ExcursionRecord {
            _join_code: join_code.clone(),
            _expires_at: expires_at,
            _participants: participants,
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
