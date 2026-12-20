use std::collections::BTreeMap;
use std::fmt::Write;
use std::sync::atomic::{AtomicI64, AtomicU64, Ordering};
use std::sync::{Arc, RwLock};
use std::time::Duration;

use crate::domain::ExcursionStore;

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
    active_websockets: AtomicI64,
    ws_frames_ok_total: AtomicU64,
    ws_frames_error_total: AtomicU64,
    ws_frame_duration: RwLock<HistogramData>,
    http_requests: RwLock<BTreeMap<(String, u16), u64>>,
    http_durations: RwLock<BTreeMap<String, HistogramData>>,
    errors: RwLock<BTreeMap<&'static str, u64>>,
    countries: RwLock<BTreeMap<String, u64>>,
}

pub struct WsConnectionGuard {
    inner: Arc<MetricsInner>,
}

impl Drop for WsConnectionGuard {
    fn drop(&mut self) {
        self.inner.active_websockets.fetch_sub(1, Ordering::Relaxed);
    }
}

#[derive(Clone, Default)]
pub struct Metrics {
    inner: Arc<MetricsInner>,
}

impl Metrics {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn ws_connected(&self) -> WsConnectionGuard {
        self.inner.active_websockets.fetch_add(1, Ordering::Relaxed);
        WsConnectionGuard {
            inner: self.inner.clone(),
        }
    }

    pub fn record_ws_frame(&self, duration: Duration, error_code: Option<&'static str>) {
        if let Some(code) = error_code {
            self.inner
                .ws_frames_error_total
                .fetch_add(1, Ordering::Relaxed);
            self.record_error(code);
        } else {
            self.inner
                .ws_frames_ok_total
                .fetch_add(1, Ordering::Relaxed);
        }
        self.inner
            .ws_frame_duration
            .write()
            .expect("ws_frame_duration lock poisoned")
            .observe(duration);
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
        let mut out = String::with_capacity(2048);
        let (active_excursions, excursions_created) = store.excursion_counts();
        let active_ws = self.inner.active_websockets.load(Ordering::Relaxed).max(0);
        let ws_ok = self.inner.ws_frames_ok_total.load(Ordering::Relaxed);
        let ws_err = self.inner.ws_frames_error_total.load(Ordering::Relaxed);

        let _ = writeln!(
            out,
            "# HELP lodestar_active_excursions Number of currently active non-expired Excursions."
        );
        let _ = writeln!(out, "# TYPE lodestar_active_excursions gauge");
        let _ = writeln!(out, "lodestar_active_excursions {active_excursions}");

        let _ = writeln!(
            out,
            "# HELP lodestar_excursions_created_total Total number of Excursions created."
        );
        let _ = writeln!(out, "# TYPE lodestar_excursions_created_total counter");
        let _ = writeln!(
            out,
            "lodestar_excursions_created_total {excursions_created}"
        );

        let _ = writeln!(
            out,
            "# HELP lodestar_active_websockets Number of currently connected WebSocket connections."
        );
        let _ = writeln!(out, "# TYPE lodestar_active_websockets gauge");
        let _ = writeln!(out, "lodestar_active_websockets {active_ws}");

        let _ = writeln!(
            out,
            "# HELP lodestar_ws_frames_total Total inbound WebSocket text frames processed."
        );
        let _ = writeln!(out, "# TYPE lodestar_ws_frames_total counter");
        let _ = writeln!(out, "lodestar_ws_frames_total{{outcome=\"ok\"}} {ws_ok}");
        let _ = writeln!(
            out,
            "lodestar_ws_frames_total{{outcome=\"error\"}} {ws_err}"
        );

        let _ = writeln!(
            out,
            "# HELP lodestar_ws_frame_duration_seconds Inbound WebSocket frame processing latency in seconds."
        );
        let _ = writeln!(out, "# TYPE lodestar_ws_frame_duration_seconds histogram");
        self.inner
            .ws_frame_duration
            .read()
            .expect("ws_frame_duration lock poisoned")
            .write_prometheus(&mut out, "lodestar_ws_frame_duration_seconds", None);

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
