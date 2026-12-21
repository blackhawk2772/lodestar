mod common;

use std::sync::Arc;

use axum::body::Body;
use axum::http::{header, Request, StatusCode};
use common::FakeClock;
use http_body_util::BodyExt;
use jiff::{SignedDuration, Timestamp};
use lodestar_backend::{build_router_with_config, ExcursionStore, HttpConfig};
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
    let json = serde_json::from_slice(&bytes).unwrap();
    (status, json)
}

#[tokio::test]
async fn metrics_tracks_active_participants_sync_requests_and_never_leaks_pii() {
    let start: Timestamp = "2026-12-21T12:00:00Z".parse().unwrap();
    let clock = FakeClock::new(start);
    let store = ExcursionStore::with_clock(Arc::new(clock.clone()));
    let app = build_router_with_config(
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

    let (status, body) = get_text(&app, "/metrics").await;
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
    let (_, body_after) = get_text(&app, "/metrics").await;
    assert!(body_after.contains("lodestar_active_participants 0"));
}

#[tokio::test]
async fn metrics_excludes_self_scrapes_clamps_unmatched_routes_and_handles_country_edge_cases() {
    let app = build_router_with_config(
        ExcursionStore::new(),
        HttpConfig {
            trust_proxy_headers: true,
        },
    );

    let (status, _) = get_text(&app, "/metrics").await;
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

    let (_, body) = get_text(&app, "/metrics").await;
    assert!(!body.contains("route=\"/metrics\""));
    assert!(body.contains("route=\"unmatched\""));
    assert!(body.contains("lodestar_requests_by_country_total{country=\"unknown\"} 2"));
}
