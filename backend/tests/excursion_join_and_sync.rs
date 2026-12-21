mod common;

use std::net::SocketAddr;
use std::sync::Arc;

use axum::body::Body;
use axum::extract::ConnectInfo;
use axum::http::{header, Request, StatusCode};
use common::FakeClock;
use http_body_util::BodyExt;
use jiff::{SignedDuration, Timestamp};
use lodestar_backend::{build_router_with_config, ExcursionStore, HttpConfig};
use serde_json::{json, Value};
use tower::ServiceExt;

async fn post_json_with_headers(
    app: &axum::Router,
    path: &str,
    headers: &[(&str, &str)],
    body: Value,
) -> (StatusCode, Value) {
    let mut builder = Request::builder()
        .method("POST")
        .uri(path)
        .header(header::CONTENT_TYPE, "application/json");
    for (k, v) in headers {
        builder = builder.header(*k, *v);
    }
    let mut req = builder
        .body(Body::from(serde_json::to_vec(&body).unwrap()))
        .unwrap();
    req.extensions_mut()
        .insert(ConnectInfo(SocketAddr::from(([127, 0, 0, 1], 40000))));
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
async fn join_normalizes_crockford_code_and_rejects_non_ascii_lookalikes() {
    let app = build_router_with_config(ExcursionStore::new(), HttpConfig::default());
    let (_, host) = post_json_with_headers(
        &app,
        "/v1/excursions",
        &[],
        json!({ "display_name": "Alex" }),
    )
    .await;
    let raw_code = host["join_code"].as_str().unwrap();
    let formatted = format!(
        "{}-{}",
        raw_code[..3].to_lowercase(),
        raw_code[3..].to_lowercase()
    );

    let (status, _) = post_json_with_headers(
        &app,
        "/v1/excursions/join",
        &[],
        json!({ "join_code": formatted, "display_name": "Sam" }),
    )
    .await;
    assert_eq!(status, StatusCode::OK);

    // Non-ASCII character whose lower byte could truncate into Crockford alphabet must fail.
    let (status, _) = post_json_with_headers(
        &app,
        "/v1/excursions/join",
        &[],
        json!({ "join_code": "K7M9P\u{0130}", "display_name": "Bad" }),
    )
    .await;
    assert_eq!(status, StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn join_enforces_30_participant_cap_and_reclaims_grace_expired_slot() {
    let start: Timestamp = "2026-12-21T12:00:00Z".parse().unwrap();
    let clock = FakeClock::new(start);
    let store = ExcursionStore::with_clock(Arc::new(clock.clone()));
    let app = build_router_with_config(store, HttpConfig::default());

    let (_, host) = post_json_with_headers(
        &app,
        "/v1/excursions",
        &[],
        json!({ "display_name": "Host" }),
    )
    .await;
    let exc_id = host["excursion_id"].as_str().unwrap();
    let code = host["join_code"].as_str().unwrap();
    let host_token = host["session_token"].as_str().unwrap();
    let sync_path = format!("/v1/excursions/{exc_id}/sync");

    for i in 1..30 {
        let (status, _) = post_json_with_headers(
            &app,
            "/v1/excursions/join",
            &[],
            json!({ "join_code": code, "display_name": format!("P{i}") }),
        )
        .await;
        assert_eq!(status, StatusCode::OK);
    }

    let (status, _) = post_json_with_headers(
        &app,
        "/v1/excursions/join",
        &[],
        json!({ "join_code": code, "display_name": "Overflow" }),
    )
    .await;
    assert_eq!(status, StatusCode::CONFLICT);

    // Keep host alive while the 29 idle peers expire after 45 minutes.
    clock.advance(SignedDuration::from_secs(30 * 60));
    let auth = format!("Bearer {host_token}");
    let (status, _) = post_json_with_headers(
        &app,
        &sync_path,
        &[("authorization", &auth)],
        json!({ "v": 1 }),
    )
    .await;
    assert_eq!(status, StatusCode::OK);

    clock.advance(SignedDuration::from_secs(16 * 60));
    let (status, _) = post_json_with_headers(
        &app,
        "/v1/excursions/join",
        &[],
        json!({ "join_code": code, "display_name": "Newcomer" }),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
}

#[tokio::test]
async fn join_rate_limits_failed_attempts_per_ip_when_proxy_headers_trusted() {
    let start: Timestamp = "2026-12-21T12:00:00Z".parse().unwrap();
    let clock = FakeClock::new(start);
    let store = ExcursionStore::with_clock(Arc::new(clock.clone()));
    let app = build_router_with_config(
        store,
        HttpConfig {
            trust_proxy_headers: true,
        },
    );

    for _ in 0..5 {
        let (status, _) = post_json_with_headers(
            &app,
            "/v1/excursions/join",
            &[("cf-connecting-ip", "203.0.113.10")],
            json!({ "join_code": "ZZZZZZ", "display_name": "Try" }),
        )
        .await;
        assert_eq!(status, StatusCode::NOT_FOUND);
    }

    let (status, _) = post_json_with_headers(
        &app,
        "/v1/excursions/join",
        &[("cf-connecting-ip", "203.0.113.10")],
        json!({ "join_code": "ZZZZZZ", "display_name": "Blocked" }),
    )
    .await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS);

    // Different IP is unaffected.
    let (status, _) = post_json_with_headers(
        &app,
        "/v1/excursions/join",
        &[("cf-connecting-ip", "203.0.113.20")],
        json!({ "join_code": "ZZZZZZ", "display_name": "Other" }),
    )
    .await;
    assert_eq!(status, StatusCode::NOT_FOUND);

    // Window resets after 60s.
    clock.advance(SignedDuration::from_secs(61));
    let (status, _) = post_json_with_headers(
        &app,
        "/v1/excursions/join",
        &[("cf-connecting-ip", "203.0.113.10")],
        json!({ "join_code": "ZZZZZZ", "display_name": "Reset" }),
    )
    .await;
    assert_eq!(status, StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn join_ignores_spoofed_proxy_headers_by_default() {
    let app = build_router_with_config(ExcursionStore::new(), HttpConfig::default());
    for i in 0..5 {
        let fake_ip = format!("198.51.100.{i}");
        let (status, _) = post_json_with_headers(
            &app,
            "/v1/excursions/join",
            &[("cf-connecting-ip", &fake_ip)],
            json!({ "join_code": "ZZZZZZ", "display_name": "Spoofer" }),
        )
        .await;
        assert_eq!(status, StatusCode::NOT_FOUND);
    }

    // 6th attempt from same real socket peer is still rate-limited despite spoofed header
    let (status, _) = post_json_with_headers(
        &app,
        "/v1/excursions/join",
        &[("cf-connecting-ip", "203.0.113.99")],
        json!({ "join_code": "ZZZZZZ", "display_name": "Spoofer" }),
    )
    .await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS);
}
