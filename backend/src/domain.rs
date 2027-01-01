use std::collections::HashMap;
use std::fmt;
use std::sync::{Arc, RwLock};

use jiff::{SignedDuration, Timestamp};
use rand::rngs::OsRng;
use rand::RngCore;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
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
const ONLINE_WINDOW_SECS: i64 = 90;
const SYNC_RATE_WINDOW_SECS: i64 = 10;
const MAX_SYNCS_PER_WINDOW: usize = 10;

pub const EXCURSION_DURATION_BUCKETS_SECS: [u64; 9] =
    [60, 300, 900, 1_800, 3_600, 7_200, 14_400, 28_800, 86_400];
pub const EXCURSION_PEAK_PARTICIPANTS_BUCKETS: [u64; 7] = [1, 2, 3, 5, 10, 20, 30];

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
    UnsupportedVersion,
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
            DomainError::UnsupportedVersion => "unsupported_version",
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

#[derive(Clone, Deserialize)]
pub struct PositionInput {
    pub lat: f64,
    pub lng: f64,
    #[serde(default)]
    pub alt_m: Option<f64>,
    #[serde(default)]
    pub heading_deg: Option<f64>,
    #[serde(default)]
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
pub struct SyncInput {
    pub v: u8,
    #[serde(default)]
    pub position: Option<PositionInput>,
    #[serde(default)]
    pub is_paused: Option<bool>,
    #[serde(default)]
    pub since_revision: Option<u64>,
}

impl fmt::Debug for SyncInput {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("SyncInput")
            .field("v", &self.v)
            .field("position", &self.position)
            .field("is_paused", &self.is_paused)
            .field("since_revision", &self.since_revision)
            .finish()
    }
}

#[derive(Debug, Clone, Serialize)]
pub struct SyncParticipantView {
    pub participant_id: Uuid,
    pub display_name: String,
    pub is_host: bool,
    pub is_paused: bool,
    pub connected: bool,
}

#[derive(Debug, Clone, Serialize)]
pub struct SyncOutput {
    pub v: u8,
    pub revision: u64,
    pub unchanged: bool,
    pub expires_at: Timestamp,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub excursion_id: Option<Uuid>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub self_participant_id: Option<Uuid>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub host_participant_id: Option<Uuid>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub join_code: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub participants: Option<Vec<SyncParticipantView>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub positions: Option<Vec<PositionView>>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct RateLimitKey([u8; 32]);

struct ParticipantRecord {
    id: Uuid,
    display_name: String,
    token_hash: [u8; 32],
    is_paused: bool,
    joined_at: Timestamp,
    last_seen_at: Timestamp,
    was_online: bool,
    sync_timestamps: Vec<Timestamp>,
}

impl ParticipantRecord {
    fn is_grace_expired(&self, now: Timestamp) -> bool {
        let cutoff = now
            .checked_sub(SignedDuration::from_secs(DISCONNECT_GRACE_SECS))
            .expect("valid disconnect grace cutoff");
        self.last_seen_at <= cutoff
    }

    fn is_online(&self, now: Timestamp) -> bool {
        let cutoff = now
            .checked_sub(SignedDuration::from_secs(ONLINE_WINDOW_SECS))
            .expect("valid online window cutoff");
        self.last_seen_at >= cutoff
    }
}

struct ExcursionRecord {
    id: Uuid,
    join_code: String,
    host_participant_id: Uuid,
    revision: u64,
    created_at: Timestamp,
    expires_at: Timestamp,
    peak_participants: usize,
    participants: HashMap<Uuid, ParticipantRecord>,
    positions: HashMap<Uuid, PositionView>,
}

impl ExcursionRecord {
    /// Evicts grace-expired Participants and expired Positions, bumping `revision` if anything changed.
    fn prune_expired(&mut self, now: Timestamp) -> (usize, usize) {
        let expired_participants = reconcile_expired_participants(self, now);
        let position_cutoff = now
            .checked_sub(SignedDuration::from_secs(POSITION_TTL_SECS))
            .expect("valid position cutoff");
        let before_pos = self.positions.len();
        self.positions
            .retain(|_, pos| pos.server_received_at > position_cutoff);
        let expired_positions = before_pos - self.positions.len();
        if expired_positions > 0 {
            self.revision += 1;
        }
        (expired_participants, expired_positions)
    }

    /// Detects any Participant whose `connected` status crossed `ONLINE_WINDOW_SECS`
    /// since the last reconciliation, updating `was_online` and bumping `revision`.
    fn reconcile_online_transitions(&mut self, now: Timestamp) -> bool {
        let mut changed = false;
        for participant in self.participants.values_mut() {
            let online = participant.is_online(now);
            if online != participant.was_online {
                participant.was_online = online;
                changed = true;
            }
        }
        if changed {
            self.revision += 1;
        }
        changed
    }
}

#[derive(Debug, Clone, Copy)]
enum CompletionReason {
    HostEnded,
    AllLeft,
    Expired,
}

#[derive(Debug, Clone, Default)]
pub struct StoreStatsSnapshot {
    pub active_excursions: usize,
    pub active_participants: usize,
    pub excursions_created_total: u64,
    pub participants_joined_host_total: u64,
    pub participants_joined_guest_total: u64,
    pub excursions_completed_host_ended_total: u64,
    pub excursions_completed_all_left_total: u64,
    pub excursions_completed_expired_total: u64,
    pub sync_responses_snapshot_total: u64,
    pub sync_responses_unchanged_total: u64,
    pub positions_received_total: u64,
    pub excursion_duration_buckets: [u64; EXCURSION_DURATION_BUCKETS_SECS.len()],
    pub excursion_duration_count: u64,
    pub excursion_duration_sum_secs: u64,
    pub excursion_peak_participants_buckets: [u64; EXCURSION_PEAK_PARTICIPANTS_BUCKETS.len()],
    pub excursion_peak_participants_count: u64,
    pub excursion_peak_participants_sum: u64,
}

#[derive(Default)]
struct LifecycleStats {
    excursions_created_total: u64,
    participants_joined_host_total: u64,
    participants_joined_guest_total: u64,
    excursions_completed_host_ended_total: u64,
    excursions_completed_all_left_total: u64,
    excursions_completed_expired_total: u64,
    sync_responses_snapshot_total: u64,
    sync_responses_unchanged_total: u64,
    positions_received_total: u64,
    excursion_duration_buckets: [u64; EXCURSION_DURATION_BUCKETS_SECS.len()],
    excursion_duration_count: u64,
    excursion_duration_sum_secs: u64,
    excursion_peak_participants_buckets: [u64; EXCURSION_PEAK_PARTICIPANTS_BUCKETS.len()],
    excursion_peak_participants_count: u64,
    excursion_peak_participants_sum: u64,
}

impl LifecycleStats {
    fn record_completed(
        &mut self,
        excursion: &ExcursionRecord,
        now: Timestamp,
        reason: CompletionReason,
    ) {
        match reason {
            CompletionReason::HostEnded => self.excursions_completed_host_ended_total += 1,
            CompletionReason::AllLeft => self.excursions_completed_all_left_total += 1,
            CompletionReason::Expired => self.excursions_completed_expired_total += 1,
        }

        let duration_secs = (now.as_second() - excursion.created_at.as_second()).max(0) as u64;
        for (idx, &bound) in EXCURSION_DURATION_BUCKETS_SECS.iter().enumerate() {
            if duration_secs <= bound {
                self.excursion_duration_buckets[idx] += 1;
            }
        }
        self.excursion_duration_count += 1;
        self.excursion_duration_sum_secs += duration_secs;

        let peak = excursion.peak_participants as u64;
        for (idx, &bound) in EXCURSION_PEAK_PARTICIPANTS_BUCKETS.iter().enumerate() {
            if peak <= bound {
                self.excursion_peak_participants_buckets[idx] += 1;
            }
        }
        self.excursion_peak_participants_count += 1;
        self.excursion_peak_participants_sum += peak;
    }
}

#[derive(Default)]
struct StoreInner {
    excursions: HashMap<Uuid, ExcursionRecord>,
    join_code_index: HashMap<String, Uuid>,
    failed_joins: HashMap<RateLimitKey, Vec<Timestamp>>,
    stats: LifecycleStats,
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
        (active, store.stats.excursions_created_total)
    }

    pub fn active_participant_count(&self) -> usize {
        let now = self.clock.now();
        let store = self.inner.read().expect("excursion store lock poisoned");
        store
            .excursions
            .values()
            .filter(|excursion| now < excursion.expires_at)
            .map(|excursion| {
                excursion
                    .participants
                    .values()
                    .filter(|p| p.is_online(now))
                    .count()
            })
            .sum()
    }

    pub fn stats_snapshot(&self) -> StoreStatsSnapshot {
        let now = self.clock.now();
        let store = self.inner.read().expect("excursion store lock poisoned");
        let mut active_excursions = 0usize;
        let mut active_participants = 0usize;
        for excursion in store.excursions.values() {
            if now < excursion.expires_at {
                active_excursions += 1;
                active_participants += excursion
                    .participants
                    .values()
                    .filter(|p| p.is_online(now))
                    .count();
            }
        }
        let s = &store.stats;
        StoreStatsSnapshot {
            active_excursions,
            active_participants,
            excursions_created_total: s.excursions_created_total,
            participants_joined_host_total: s.participants_joined_host_total,
            participants_joined_guest_total: s.participants_joined_guest_total,
            excursions_completed_host_ended_total: s.excursions_completed_host_ended_total,
            excursions_completed_all_left_total: s.excursions_completed_all_left_total,
            excursions_completed_expired_total: s.excursions_completed_expired_total,
            sync_responses_snapshot_total: s.sync_responses_snapshot_total,
            sync_responses_unchanged_total: s.sync_responses_unchanged_total,
            positions_received_total: s.positions_received_total,
            excursion_duration_buckets: s.excursion_duration_buckets,
            excursion_duration_count: s.excursion_duration_count,
            excursion_duration_sum_secs: s.excursion_duration_sum_secs,
            excursion_peak_participants_buckets: s.excursion_peak_participants_buckets,
            excursion_peak_participants_count: s.excursion_peak_participants_count,
            excursion_peak_participants_sum: s.excursion_peak_participants_sum,
        }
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
            last_seen_at: now,
            was_online: true,
            sync_timestamps: Vec::new(),
        };

        let mut participants = HashMap::new();
        participants.insert(participant_id, host);

        let record = ExcursionRecord {
            id: excursion_id,
            join_code: join_code.clone(),
            host_participant_id: participant_id,
            revision: 1,
            created_at: now,
            expires_at,
            peak_participants: 1,
            participants,
            positions: HashMap::new(),
        };

        store
            .join_code_index
            .insert(join_code.clone(), excursion_id);
        store.excursions.insert(excursion_id, record);
        store.stats.excursions_created_total += 1;
        store.stats.participants_joined_host_total += 1;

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

        if evict_if_empty_or_expired(&mut store, excursion_id, now) {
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
            is_paused: false,
            joined_at: now,
            last_seen_at: now,
            was_online: true,
            sync_timestamps: Vec::new(),
        };
        excursion.participants.insert(participant_id, participant);
        excursion.peak_participants = excursion
            .peak_participants
            .max(excursion.participants.len());
        excursion.revision += 1;
        let expires_at = excursion.expires_at;
        store.stats.participants_joined_guest_total += 1;

        Ok(JoinedExcursion {
            excursion_id,
            participant_id,
            session_token,
            expires_at,
        })
    }

    pub fn sync_excursion(
        &self,
        excursion_id: Uuid,
        session_token: &str,
        req: SyncInput,
    ) -> Result<SyncOutput, DomainError> {
        if req.v != 1 {
            return Err(DomainError::UnsupportedVersion);
        }
        // Validate uploaded position BEFORE acquiring/mutating any store state.
        if let Some(ref pos) = req.position {
            pos.validate()?;
        }

        let provided_hash: [u8; 32] = Sha256::digest(session_token.as_bytes()).into();
        let now = self.clock.now();

        let mut store = self.inner.write().expect("excursion store lock poisoned");
        let (excursion, caller_id) =
            authorize_excursion_mut(&mut store, excursion_id, &provided_hash, now, false)?;

        // Enforce per-session sync rate limit before mutating participant state.
        let rate_cutoff = now
            .checked_sub(SignedDuration::from_secs(SYNC_RATE_WINDOW_SECS))
            .expect("valid sync rate limit cutoff");
        {
            let caller = excursion
                .participants
                .get_mut(&caller_id)
                .ok_or(DomainError::Unauthorized)?;
            caller.sync_timestamps.retain(|ts| *ts > rate_cutoff);
            if caller.sync_timestamps.len() >= MAX_SYNCS_PER_WINDOW {
                return Err(DomainError::RateLimited);
            }
            caller.sync_timestamps.push(now);
            caller.last_seen_at = now;
        }

        let (_, expired_positions) = excursion.prune_expired(now);
        let online_changed = excursion.reconcile_online_transitions(now);

        let mut pause_flipped = false;
        let caller_paused = {
            let caller = excursion
                .participants
                .get_mut(&caller_id)
                .ok_or(DomainError::Unauthorized)?;
            if let Some(next_paused) = req.is_paused {
                if caller.is_paused != next_paused {
                    caller.is_paused = next_paused;
                    pause_flipped = true;
                }
            }
            caller.is_paused
        };

        let mut position_updated = false;
        if !caller_paused {
            if let Some(input) = req.position {
                let position = PositionView {
                    target_id: caller_id,
                    target_kind: TargetKind::Participant,
                    lat: input.lat,
                    lng: input.lng,
                    alt_m: input.alt_m,
                    heading_deg: input.heading_deg,
                    accuracy_m: input.accuracy_m,
                    recorded_at: input.recorded_at,
                    server_received_at: now,
                };
                excursion.positions.insert(caller_id, position);
                position_updated = true;
            }
        }

        if pause_flipped || position_updated {
            excursion.revision += 1;
        }

        let unchanged = expired_positions == 0
            && !online_changed
            && !pause_flipped
            && !position_updated
            && req.since_revision == Some(excursion.revision);

        if unchanged {
            let revision = excursion.revision;
            let expires_at = excursion.expires_at;
            store.stats.sync_responses_unchanged_total += 1;
            if position_updated {
                store.stats.positions_received_total += 1;
            }
            return Ok(SyncOutput {
                v: 1,
                revision,
                unchanged: true,
                expires_at,
                excursion_id: None,
                self_participant_id: None,
                host_participant_id: None,
                join_code: None,
                participants: None,
                positions: None,
            });
        }

        let output = build_sync_snapshot(excursion, caller_id, caller_paused, now);
        store.stats.sync_responses_snapshot_total += 1;
        if position_updated {
            store.stats.positions_received_total += 1;
        }
        Ok(output)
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
            excursion.revision += 1;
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
        excursion.revision += 1;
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
            excursion.join_code.clone()
        };

        store.join_code_index.remove(&join_code);
        if let Some(removed) = store.excursions.remove(&excursion_id) {
            store
                .stats
                .record_completed(&removed, now, CompletionReason::HostEnded);
        }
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
            excursion.revision += 1;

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
            if let Some(removed) = store.excursions.remove(&excursion_id) {
                store
                    .stats
                    .record_completed(&removed, now, CompletionReason::AllLeft);
            }
        }
        Ok(())
    }

    pub fn reap_expired(&self) -> ReapSummary {
        let now = self.clock.now();
        let failed_join_cutoff = now
            .checked_sub(SignedDuration::from_secs(FAILED_JOIN_WINDOW_SECS))
            .expect("valid failed join cutoff");

        let mut store = self.inner.write().expect("excursion store lock poisoned");
        let mut summary = ReapSummary::default();

        let mut excursions_to_remove: Vec<(Uuid, String)> = Vec::new();
        for (&excursion_id, excursion) in store.excursions.iter_mut() {
            if now >= excursion.expires_at {
                excursions_to_remove.push((excursion_id, excursion.join_code.clone()));
                summary.expired_excursions += 1;
                continue;
            }

            let (expired_participants, expired_positions) = excursion.prune_expired(now);
            summary.expired_participants += expired_participants;
            summary.expired_positions += expired_positions;

            if excursion.participants.is_empty() {
                excursions_to_remove.push((excursion_id, excursion.join_code.clone()));
                summary.expired_excursions += 1;
            } else {
                excursion.reconcile_online_transitions(now);
            }
        }

        for (excursion_id, join_code) in excursions_to_remove {
            if let Some(removed) = store.excursions.remove(&excursion_id) {
                store
                    .stats
                    .record_completed(&removed, now, CompletionReason::Expired);
            }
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
}

fn evict_if_empty_or_expired(store: &mut StoreInner, excursion_id: Uuid, now: Timestamp) -> bool {
    let should_evict = match store.excursions.get_mut(&excursion_id) {
        None => return true,
        Some(excursion) => {
            if now >= excursion.expires_at {
                true
            } else {
                reconcile_expired_participants(excursion, now);
                excursion.participants.is_empty()
            }
        }
    };
    if should_evict {
        if let Some(removed) = store.excursions.remove(&excursion_id) {
            store.join_code_index.remove(&removed.join_code);
            store
                .stats
                .record_completed(&removed, now, CompletionReason::Expired);
        }
    }
    should_evict
}

fn authorize_excursion_mut<'a>(
    store: &'a mut StoreInner,
    excursion_id: Uuid,
    provided_hash: &[u8; 32],
    now: Timestamp,
    require_host: bool,
) -> Result<(&'a mut ExcursionRecord, Uuid), DomainError> {
    if evict_if_empty_or_expired(store, excursion_id, now) {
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
    }
}

/// Evicts grace-expired Participants and their Positions, increments revision,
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
    }
    if !expired.is_empty() {
        excursion.revision += 1;
    }
    excursion.positions.retain(|target_id, pos| {
        pos.target_kind != TargetKind::Participant || excursion.participants.contains_key(target_id)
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

fn build_sync_snapshot(
    excursion: &ExcursionRecord,
    caller_id: Uuid,
    caller_paused: bool,
    now: Timestamp,
) -> SyncOutput {
    let mut sorted: Vec<&ParticipantRecord> = excursion.participants.values().collect();
    sorted.sort_by_key(|p| (p.joined_at, p.id));

    let participants = sorted
        .into_iter()
        .map(|p| SyncParticipantView {
            participant_id: p.id,
            display_name: p.display_name.clone(),
            is_host: p.id == excursion.host_participant_id,
            is_paused: p.is_paused,
            connected: p.is_online(now),
        })
        .collect();

    let positions = if caller_paused {
        Vec::new()
    } else {
        let mut out: Vec<PositionView> = excursion.positions.values().cloned().collect();
        out.sort_by_key(|p| p.target_id);
        out
    };

    let join_code = if caller_id == excursion.host_participant_id {
        Some(excursion.join_code.clone())
    } else {
        None
    };

    SyncOutput {
        v: 1,
        revision: excursion.revision,
        unchanged: false,
        expires_at: excursion.expires_at,
        excursion_id: Some(excursion.id),
        self_participant_id: Some(caller_id),
        host_participant_id: Some(excursion.host_participant_id),
        join_code,
        participants: Some(participants),
        positions: Some(positions),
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
