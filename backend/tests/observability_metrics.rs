mod common;

use std::sync::Arc;

use axum::body::Body;
use axum::http::{header, Request, StatusCode};
use common::FakeClock;
use http_body_util::BodyExt;
use jiff::{SignedDuration, Timestamp};
use lodestar_backend::{build_routers_with_config, ExcursionStore, HttpConfig};
use serde_json::{json, Value};
use tower::ServiceExt;

async fn get_text(app: &axum::Router, path: &str) -> (StatusCode, String) {
    let req = Request::builder().uri(path).body(Body::empty()).unwrap();
    let resp = app.clone().oneshot(req).await.unwrap();
    let status = resp.status();
    let bytes = resp.into_body().collect().await.unwrap().to_bytes();
    (status, String::from_utf8(bytes.to_vec()).unwrap())
}

async fn post_json(
    app: &axum::Router,
    path: &str,
    bearer: Option<&str>,
    cf_country: Option<&str>,
    body: Value,
) -> (StatusCode, Value) {
    let mut builder = Request::builder()
        .method("POST")
        .uri(path)
        .header(header::CONTENT_TYPE, "application/json");
    if let Some(token) = bearer {
        builder = builder.header(header::AUTHORIZATION, format!("Bearer {token}"));
    }
    if let Some(country) = cf_country {
        builder = builder.header("cf-ipcountry", country);
    }
    let req = builder
        .body(Body::from(serde_json::to_vec(&body).unwrap()))
        .unwrap();
    let resp = app.clone().oneshot(req).await.unwrap();
    let status = resp.status();
    let bytes = resp.into_body().collect().await.unwrap().to_bytes();
    let json = if bytes.is_empty() {
        Value::Null
    } else {
        serde_json::from_slice(&bytes).unwrap()
    };
    (status, json)
}

#[tokio::test]
async fn metrics_tracks_active_participants_sync_requests_and_never_leaks_pii() {
    let start: Timestamp = "2026-12-21T12:00:00Z".parse().unwrap();
    let clock = FakeClock::new(start);
    let store = ExcursionStore::with_clock(Arc::new(clock.clone()));
    let (app, metrics_app) = build_routers_with_config(
        store,
        HttpConfig {
            trust_proxy_headers: true,
        },
    );

    let (_, host) = post_json(
        &app,
        "/v1/excursions",
        None,
        Some("de"),
        json!({ "display_name": "Alex" }),
    )
    .await;
    let exc_id = host["excursion_id"].as_str().unwrap();
    let host_token = host["session_token"].as_str().unwrap();
    let sync_path = format!("/v1/excursions/{exc_id}/sync");

    let (status, _) = post_json(
        &app,
        &sync_path,
        Some(host_token),
        Some("de"),
        json!({
            "v": 1,
            "position": { "lat": 52.520008, "lng": 13.404954, "recorded_at": "2026-12-21T12:00:00Z" }
        }),
    )
    .await;
    assert_eq!(status, StatusCode::OK);

    // Public router must not expose /metrics.
    let (public_status, _) = get_text(&app, "/metrics").await;
    assert_eq!(public_status, StatusCode::NOT_FOUND);

    let (status, body) = get_text(&metrics_app, "/metrics").await;
    assert_eq!(status, StatusCode::OK);
    assert!(body.contains("lodestar_active_excursions 1"));
    assert!(body.contains("lodestar_excursions_created_total 1"));
    assert!(body.contains("lodestar_active_participants 1"));
    assert!(body.contains(
        "lodestar_http_requests_total{route=\"/v1/excursions/{id}/sync\",status=\"200\"} 1"
    ));
    assert!(body.contains("lodestar_requests_by_country_total{country=\"DE\"} 2"));
    assert!(!body.contains("lodestar_active_websockets"));
    assert!(!body.contains("52.520008"));
    assert!(!body.contains("13.404954"));
    assert!(!body.contains(host_token));

    // After online window expires (91s), active_participants drops to 0.
    clock.advance(SignedDuration::from_secs(91));
    let (_, body_after) = get_text(&metrics_app, "/metrics").await;
    assert!(body_after.contains("lodestar_active_participants 0"));
}

#[tokio::test]
async fn metrics_excludes_self_scrapes_clamps_unmatched_routes_and_handles_country_edge_cases() {
    let (app, metrics_app) = build_routers_with_config(
        ExcursionStore::new(),
        HttpConfig {
            trust_proxy_headers: true,
        },
    );

    let (status, _) = get_text(&metrics_app, "/metrics").await;
    assert_eq!(status, StatusCode::OK);
    let _ = get_text(&app, "/does-not-exist-123").await;
    let _ = post_json(
        &app,
        "/v1/excursions",
        None,
        Some("bad!!"),
        json!({ "display_name": "A" }),
    )
    .await;

    let (_, body) = get_text(&metrics_app, "/metrics").await;
    assert!(!body.contains("route=\"/metrics\""));
    assert!(body.contains("route=\"unmatched\""));
    assert!(body.contains("lodestar_requests_by_country_total{country=\"unknown\"} 2"));
}

#[tokio::test]
async fn metrics_exposes_zero_initialized_lifecycle_series_and_tracks_completed_excursions() {
    let start: Timestamp = "2026-12-21T12:00:00Z".parse().unwrap();
    let clock = FakeClock::new(start);
    let store = ExcursionStore::with_clock(Arc::new(clock.clone()));
    let (app, metrics_app) = build_routers_with_config(
        store.clone(),
        HttpConfig {
            trust_proxy_headers: true,
        },
    );

    // Fresh server exposes all fixed-cardinality lifecycle series at 0.
    let (_, initial) = get_text(&metrics_app, "/metrics").await;
    assert!(initial.contains("lodestar_participants_joined_total{role=\"host\"} 0"));
    assert!(initial.contains("lodestar_participants_joined_total{role=\"guest\"} 0"));
    assert!(initial.contains("lodestar_excursions_completed_total{reason=\"host_ended\"} 0"));
    assert!(initial.contains("lodestar_excursions_completed_total{reason=\"all_left\"} 0"));
    assert!(initial.contains("lodestar_excursions_completed_total{reason=\"expired\"} 0"));
    assert!(initial.contains("lodestar_excursion_duration_seconds_count 0"));
    assert!(initial.contains("lodestar_excursion_peak_participants_count 0"));
    assert!(initial.contains("lodestar_sync_responses_total{outcome=\"snapshot\"} 0"));
    assert!(initial.contains("lodestar_sync_responses_total{outcome=\"unchanged\"} 0"));
    assert!(initial.contains("lodestar_positions_received_total 0"));

    // Excursion 1: Host creates, Guest joins, Host uploads Position + polls unchanged, Host ends after 10 min (peak=2).
    let (_, host1) = post_json(
        &app,
        "/v1/excursions",
        None,
        Some("es"),
        json!({ "display_name": "HostOne" }),
    )
    .await;
    let exc1_id = host1["excursion_id"].as_str().unwrap();
    let exc1_code = host1["join_code"].as_str().unwrap();
    let host1_token = host1["session_token"].as_str().unwrap();
    let (_, guest1) = post_json(
        &app,
        "/v1/excursions/join",
        None,
        Some("es"),
        json!({ "join_code": exc1_code, "display_name": "GuestOne" }),
    )
    .await;
    let guest1_token = guest1["session_token"].as_str().unwrap();
    let sync1_path = format!("/v1/excursions/{exc1_id}/sync");
    let (status, sync_body) = post_json(
        &app,
        &sync1_path,
        Some(host1_token),
        Some("es"),
        json!({
            "v": 1,
            "position": { "lat": 40.4168, "lng": -3.7038, "recorded_at": "2026-12-21T12:00:00Z" }
        }),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let rev = sync_body["revision"].as_u64().unwrap();
    let (status, unchanged_body) = post_json(
        &app,
        &sync1_path,
        Some(host1_token),
        Some("es"),
        json!({ "v": 1, "since_revision": rev }),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(unchanged_body["unchanged"], true);

    clock.advance(SignedDuration::from_secs(600));
    let (status, _) = post_json(
        &app,
        &format!("/v1/excursions/{exc1_id}/end"),
        Some(host1_token),
        Some("es"),
        json!({}),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    // Excursion 2: solo Host creates and leaves after 120s (all_left, peak=1).
    let (_, host2) = post_json(
        &app,
        "/v1/excursions",
        None,
        Some("fr"),
        json!({ "display_name": "SoloHost" }),
    )
    .await;
    let exc2_id = host2["excursion_id"].as_str().unwrap();
    let host2_token = host2["session_token"].as_str().unwrap();
    clock.advance(SignedDuration::from_secs(120));
    let (status, _) = post_json(
        &app,
        &format!("/v1/excursions/{exc2_id}/leave"),
        Some(host2_token),
        Some("fr"),
        json!({}),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    // Excursion 3: Host creates and lets it expire after 24h via reaper (expired, peak=1).
    let (_, host3) = post_json(
        &app,
        "/v1/excursions",
        None,
        Some("de"),
        json!({ "display_name": "ExpireHost" }),
    )
    .await;
    let host3_token = host3["session_token"].as_str().unwrap();
    let exc3_code = host3["join_code"].as_str().unwrap();
    clock.advance(SignedDuration::from_hours(24));
    let reaped = store.reap_expired();
    assert_eq!(reaped.expired_excursions, 1);

    let (_, metrics) = get_text(&metrics_app, "/metrics").await;
    assert!(metrics.contains("lodestar_excursions_created_total 3"));
    assert!(metrics.contains("lodestar_participants_joined_total{role=\"host\"} 3"));
    assert!(metrics.contains("lodestar_participants_joined_total{role=\"guest\"} 1"));
    assert!(metrics.contains("lodestar_excursions_completed_total{reason=\"host_ended\"} 1"));
    assert!(metrics.contains("lodestar_excursions_completed_total{reason=\"all_left\"} 1"));
    assert!(metrics.contains("lodestar_excursions_completed_total{reason=\"expired\"} 1"));
    assert!(metrics.contains("lodestar_sync_responses_total{outcome=\"snapshot\"} 1"));
    assert!(metrics.contains("lodestar_sync_responses_total{outcome=\"unchanged\"} 1"));
    assert!(metrics.contains("lodestar_positions_received_total 1"));
    assert!(metrics.contains("lodestar_excursion_duration_seconds_count 3"));
    assert!(metrics.contains("lodestar_excursion_duration_seconds_sum 87120")); // 600 + 120 + 86400
    assert!(metrics.contains("lodestar_excursion_duration_seconds_bucket{le=\"300\"} 1"));
    assert!(metrics.contains("lodestar_excursion_duration_seconds_bucket{le=\"900\"} 2"));
    assert!(metrics.contains("lodestar_excursion_duration_seconds_bucket{le=\"86400\"} 3"));
    assert!(metrics.contains("lodestar_excursion_peak_participants_count 3"));
    assert!(metrics.contains("lodestar_excursion_peak_participants_sum 4")); // 2 + 1 + 1
    assert!(metrics.contains("lodestar_excursion_peak_participants_bucket{le=\"1\"} 2"));
    assert!(metrics.contains("lodestar_excursion_peak_participants_bucket{le=\"2\"} 3"));

    // Zero PII invariants: no coordinates, display names, join codes, or session tokens.
    for forbidden in [
        "40.4168",
        "-3.7038",
        "HostOne",
        "GuestOne",
        "SoloHost",
        "ExpireHost",
        exc1_code,
        exc3_code,
        host1_token,
        guest1_token,
        host2_token,
        host3_token,
    ] {
        assert!(
            !metrics.contains(forbidden),
            "metrics leaked forbidden value: {forbidden}"
        );
    }
}
