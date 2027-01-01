use std::collections::BTreeMap;
use std::fmt::Write;
use std::sync::{Arc, RwLock};
use std::time::Duration;

use crate::domain::{
    ExcursionStore, EXCURSION_DURATION_BUCKETS_SECS, EXCURSION_PEAK_PARTICIPANTS_BUCKETS,
};

pub const PROMETHEUS_CONTENT_TYPE: &str = "text/plain; version=0.0.4; charset=utf-8";

const LATENCY_BUCKETS_SECS: [f64; 11] = [
    0.001, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 5.0,
];

#[derive(Default)]
struct HistogramData {
    buckets: [u64; LATENCY_BUCKETS_SECS.len()],
    count: u64,
    sum_secs: f64,
}

impl HistogramData {
    fn observe(&mut self, duration: Duration) {
        let secs = duration.as_secs_f64();
        for (idx, &bound) in LATENCY_BUCKETS_SECS.iter().enumerate() {
            if secs <= bound {
                self.buckets[idx] += 1;
            }
        }
        self.count += 1;
        self.sum_secs += secs;
    }

    fn write_prometheus(&self, out: &mut String, name: &str, extra_label: Option<(&str, &str)>) {
        let prefix = match extra_label {
            Some((k, v)) => format!("{k}=\"{v}\","),
            None => String::new(),
        };
        let suffix = match extra_label {
            Some((k, v)) => format!("{{{k}=\"{v}\"}}"),
            None => String::new(),
        };

        for (idx, &bound) in LATENCY_BUCKETS_SECS.iter().enumerate() {
            let _ = writeln!(
                out,
                "{name}_bucket{{{prefix}le=\"{bound}\"}} {}",
                self.buckets[idx]
            );
        }
        let _ = writeln!(out, "{name}_bucket{{{prefix}le=\"+Inf\"}} {}", self.count);
        let _ = writeln!(out, "{name}_sum{suffix} {:.6}", self.sum_secs);
        let _ = writeln!(out, "{name}_count{suffix} {}", self.count);
    }
}

#[derive(Default)]
struct MetricsInner {
    http_requests: RwLock<BTreeMap<(String, u16), u64>>,
    http_durations: RwLock<BTreeMap<String, HistogramData>>,
    errors: RwLock<BTreeMap<&'static str, u64>>,
    countries: RwLock<BTreeMap<String, u64>>,
}

#[derive(Clone, Default)]
pub struct Metrics {
    inner: Arc<MetricsInner>,
}

impl Metrics {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn observe_http_request(
        &self,
        route: &str,
        status: u16,
        duration: Duration,
        trust_proxy_headers: bool,
        cf_country_header: Option<&str>,
    ) {
        if route == "/metrics" {
            return;
        }
        {
            let mut map = self
                .inner
                .http_requests
                .write()
                .expect("http_requests lock poisoned");
            *map.entry((route.to_string(), status)).or_insert(0) += 1;
        }
        {
            let mut durations = self
                .inner
                .http_durations
                .write()
                .expect("http_durations lock poisoned");
            durations
                .entry(route.to_string())
                .or_default()
                .observe(duration);
        }
        if trust_proxy_headers {
            let normalized = normalize_country_code(cf_country_header);
            let mut countries = self
                .inner
                .countries
                .write()
                .expect("countries lock poisoned");
            *countries.entry(normalized).or_insert(0) += 1;
        }
    }

    pub fn record_error(&self, kind: &'static str) {
        let mut errors = self.inner.errors.write().expect("errors lock poisoned");
        *errors.entry(kind).or_insert(0) += 1;
    }

    pub fn render_prometheus(&self, store: &ExcursionStore) -> String {
        let mut out = String::with_capacity(4096);
        let stats = store.stats_snapshot();

        let _ = writeln!(
            out,
            "# HELP lodestar_active_excursions Number of currently active non-expired Excursions."
        );
        let _ = writeln!(out, "# TYPE lodestar_active_excursions gauge");
        let _ = writeln!(
            out,
            "lodestar_active_excursions {}",
            stats.active_excursions
        );

        let _ = writeln!(
            out,
            "# HELP lodestar_excursions_created_total Total number of Excursions created."
        );
        let _ = writeln!(out, "# TYPE lodestar_excursions_created_total counter");
        let _ = writeln!(
            out,
            "lodestar_excursions_created_total {}",
            stats.excursions_created_total
        );

        let _ = writeln!(
            out,
            "# HELP lodestar_active_participants Number of active Participants synced within the online window."
        );
        let _ = writeln!(out, "# TYPE lodestar_active_participants gauge");
        let _ = writeln!(
            out,
            "lodestar_active_participants {}",
            stats.active_participants
        );

        let _ = writeln!(
            out,
            "# HELP lodestar_participants_joined_total Total Participants who created or joined an Excursion by role."
        );
        let _ = writeln!(out, "# TYPE lodestar_participants_joined_total counter");
        let _ = writeln!(
            out,
            "lodestar_participants_joined_total{{role=\"host\"}} {}",
            stats.participants_joined_host_total
        );
        let _ = writeln!(
            out,
            "lodestar_participants_joined_total{{role=\"guest\"}} {}",
            stats.participants_joined_guest_total
        );

        let _ = writeln!(
            out,
            "# HELP lodestar_excursions_completed_total Total completed Excursions by completion reason."
        );
        let _ = writeln!(out, "# TYPE lodestar_excursions_completed_total counter");
        let _ = writeln!(
            out,
            "lodestar_excursions_completed_total{{reason=\"host_ended\"}} {}",
            stats.excursions_completed_host_ended_total
        );
        let _ = writeln!(
            out,
            "lodestar_excursions_completed_total{{reason=\"all_left\"}} {}",
            stats.excursions_completed_all_left_total
        );
        let _ = writeln!(
            out,
            "lodestar_excursions_completed_total{{reason=\"expired\"}} {}",
            stats.excursions_completed_expired_total
        );

        let _ = writeln!(
            out,
            "# HELP lodestar_excursion_duration_seconds Lifetime of completed Excursions in seconds."
        );
        let _ = writeln!(out, "# TYPE lodestar_excursion_duration_seconds histogram");
        for (idx, &bound) in EXCURSION_DURATION_BUCKETS_SECS.iter().enumerate() {
            let _ = writeln!(
                out,
                "lodestar_excursion_duration_seconds_bucket{{le=\"{bound}\"}} {}",
                stats.excursion_duration_buckets[idx]
            );
        }
        let _ = writeln!(
            out,
            "lodestar_excursion_duration_seconds_bucket{{le=\"+Inf\"}} {}",
            stats.excursion_duration_count
        );
        let _ = writeln!(
            out,
            "lodestar_excursion_duration_seconds_sum {}",
            stats.excursion_duration_sum_secs
        );
        let _ = writeln!(
            out,
            "lodestar_excursion_duration_seconds_count {}",
            stats.excursion_duration_count
        );

        let _ = writeln!(
            out,
            "# HELP lodestar_excursion_peak_participants Peak Participant count reached by completed Excursions."
        );
        let _ = writeln!(out, "# TYPE lodestar_excursion_peak_participants histogram");
        for (idx, &bound) in EXCURSION_PEAK_PARTICIPANTS_BUCKETS.iter().enumerate() {
            let _ = writeln!(
                out,
                "lodestar_excursion_peak_participants_bucket{{le=\"{bound}\"}} {}",
                stats.excursion_peak_participants_buckets[idx]
            );
        }
        let _ = writeln!(
            out,
            "lodestar_excursion_peak_participants_bucket{{le=\"+Inf\"}} {}",
            stats.excursion_peak_participants_count
        );
        let _ = writeln!(
            out,
            "lodestar_excursion_peak_participants_sum {}",
            stats.excursion_peak_participants_sum
        );
        let _ = writeln!(
            out,
            "lodestar_excursion_peak_participants_count {}",
            stats.excursion_peak_participants_count
        );

        let _ = writeln!(
            out,
            "# HELP lodestar_sync_responses_total Total sync responses by outcome."
        );
        let _ = writeln!(out, "# TYPE lodestar_sync_responses_total counter");
        let _ = writeln!(
            out,
            "lodestar_sync_responses_total{{outcome=\"snapshot\"}} {}",
            stats.sync_responses_snapshot_total
        );
        let _ = writeln!(
            out,
            "lodestar_sync_responses_total{{outcome=\"unchanged\"}} {}",
            stats.sync_responses_unchanged_total
        );

        let _ = writeln!(
            out,
            "# HELP lodestar_positions_received_total Total Position updates received via sync."
        );
        let _ = writeln!(out, "# TYPE lodestar_positions_received_total counter");
        let _ = writeln!(
            out,
            "lodestar_positions_received_total {}",
            stats.positions_received_total
        );

        let _ = writeln!(
            out,
            "# HELP lodestar_http_requests_total Total HTTP requests handled by route and status."
        );
        let _ = writeln!(out, "# TYPE lodestar_http_requests_total counter");
        for ((route, status), count) in self
            .inner
            .http_requests
            .read()
            .expect("http_requests lock poisoned")
            .iter()
        {
            let _ = writeln!(
                out,
                "lodestar_http_requests_total{{route=\"{route}\",status=\"{status}\"}} {count}"
            );
        }

        let _ = writeln!(
            out,
            "# HELP lodestar_http_request_duration_seconds HTTP request latency in seconds by route."
        );
        let _ = writeln!(
            out,
            "# TYPE lodestar_http_request_duration_seconds histogram"
        );
        for (route, hist) in self
            .inner
            .http_durations
            .read()
            .expect("http_durations lock poisoned")
            .iter()
        {
            hist.write_prometheus(
                &mut out,
                "lodestar_http_request_duration_seconds",
                Some(("route", route)),
            );
        }

        let _ = writeln!(
            out,
            "# HELP lodestar_errors_total Total domain and protocol errors by kind."
        );
        let _ = writeln!(out, "# TYPE lodestar_errors_total counter");
        for (kind, count) in self
            .inner
            .errors
            .read()
            .expect("errors lock poisoned")
            .iter()
        {
            let _ = writeln!(out, "lodestar_errors_total{{kind=\"{kind}\"}} {count}");
        }

        let _ = writeln!(
            out,
            "# HELP lodestar_requests_by_country_total Total HTTP requests by coarse CF-IPCountry code."
        );
        let _ = writeln!(out, "# TYPE lodestar_requests_by_country_total counter");
        for (country, count) in self
            .inner
            .countries
            .read()
            .expect("countries lock poisoned")
            .iter()
        {
            let _ = writeln!(
                out,
                "lodestar_requests_by_country_total{{country=\"{country}\"}} {count}"
            );
        }

        out
    }
}

fn normalize_country_code(raw: Option<&str>) -> String {
    let Some(trimmed) = raw.map(str::trim) else {
        return "unknown".to_string();
    };
    let upper = trimmed.to_ascii_uppercase();
    if upper == "T1" || upper == "XX" {
        return upper;
    }
    let bytes = upper.as_bytes();
    if bytes.len() == 2 && bytes[0].is_ascii_uppercase() && bytes[1].is_ascii_uppercase() {
        upper
    } else {
        "unknown".to_string()
    }
}
