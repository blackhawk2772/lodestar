mod common;

use std::net::SocketAddr;
use std::sync::Arc;
use std::time::Duration;

use axum::body::Body;
use axum::http::{header, Request, StatusCode};
use common::FakeClock;
use futures_util::{SinkExt, StreamExt};
use http_body_util::BodyExt;
use jiff::SignedDuration;
use lodestar_backend::{build_router, build_router_with_config, ExcursionStore, HttpConfig};
use serde_json::json;
use tokio::net::TcpListener;
use tokio_tungstenite::tungstenite::client::IntoClientRequest;
use tokio_tungstenite::tungstenite::http::HeaderValue;
use tokio_tungstenite::tungstenite::Message;
use tower::ServiceExt;

async fn scrape_metrics(app: axum::Router) -> (StatusCode, String, String) {
    let response = app
        .oneshot(
            Request::builder()
                .uri("/metrics")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    let status = response.status();
    let content_type = response
        .headers()
        .get(header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .unwrap_or("")
        .to_string();
    let bytes = response.into_body().collect().await.unwrap().to_bytes();
    let body = String::from_utf8(bytes.to_vec()).unwrap();
    (status, content_type, body)
}

#[tokio::test]
async fn metrics_endpoint_returns_prometheus_text_and_tracks_excursion_counts() {
    let clock = FakeClock::new("2026-12-19T20:00:00Z".parse().unwrap());
    let store = ExcursionStore::with_clock(Arc::new(clock.clone()));
    let app = build_router(store);

    let (status, content_type, body) = scrape_metrics(app.clone()).await;
    assert_eq!(status, StatusCode::OK);
    assert!(
        content_type.starts_with("text/plain; version=0.0.4"),
        "unexpected content-type: {content_type}"
    );
    assert!(body.contains("lodestar_active_excursions 0\n"), "{body}");
    assert!(
        body.contains("lodestar_excursions_created_total 0\n"),
        "{body}"
    );
    assert!(body.contains("lodestar_active_websockets 0\n"), "{body}");

    // Create one Excursion
    let create_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/v1/excursions")
                .header("content-type", "application/json")
                .body(Body::from(json!({ "display_name": "Alex" }).to_string()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(create_resp.status(), StatusCode::CREATED);

    let (_, _, body) = scrape_metrics(app.clone()).await;
    assert!(body.contains("lodestar_active_excursions 1\n"), "{body}");
    assert!(
        body.contains("lodestar_excursions_created_total 1\n"),
        "{body}"
    );

    // Advance past 24h TTL: active drops to 0, total stays 1
    clock.advance(SignedDuration::from_hours(24));
    let (_, _, body) = scrape_metrics(app).await;
    assert!(body.contains("lodestar_active_excursions 0\n"), "{body}");
    assert!(
        body.contains("lodestar_excursions_created_total 1\n"),
        "{body}"
    );
}

async fn spawn_server(store: ExcursionStore, config: HttpConfig) -> SocketAddr {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    let app = build_router_with_config(store, config);
    tokio::spawn(async move {
        axum::serve(
            listener,
            app.into_make_service_with_connect_info::<SocketAddr>(),
        )
        .await
        .unwrap();
    });
    addr
}

async fn http_get_text(addr: SocketAddr, path: &str) -> String {
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    let mut stream = tokio::net::TcpStream::connect(addr).await.unwrap();
    let req = format!("GET {path} HTTP/1.1\r\nHost: {addr}\r\nConnection: close\r\n\r\n");
    stream.write_all(req.as_bytes()).await.unwrap();
    let mut buf = Vec::new();
    stream.read_to_end(&mut buf).await.unwrap();
    let raw = String::from_utf8(buf).unwrap();
    raw.split_once("\r\n\r\n").unwrap().1.to_string()
}

#[tokio::test]
async fn metrics_tracks_active_websockets_ws_frames_latencies_and_errors() {
    let store = ExcursionStore::new();
    let host = store.create_excursion("Alex").unwrap();
    let addr = spawn_server(store, HttpConfig::default()).await;

    let url = format!("ws://{addr}/v1/excursions/{}/ws", host.excursion_id);
    let mut req = url.into_client_request().unwrap();
    req.headers_mut().insert(
        "Authorization",
        HeaderValue::from_str(&format!("Bearer {}", host.session_token)).unwrap(),
    );
    let (mut ws, _) = tokio_tungstenite::connect_async(req).await.unwrap();

    // Drain initial snapshot so server has finished upgrading
    let _snap = tokio::time::timeout(Duration::from_secs(3), ws.next())
        .await
        .unwrap()
        .unwrap()
        .unwrap();

    let body = http_get_text(addr, "/metrics").await;
    assert!(body.contains("lodestar_active_websockets 1\n"), "{body}");

    // Send 1 valid PositionUpdate and 1 invalid frame
    let valid = json!({
        "v": 1,
        "type": "position_update",
        "lat": 37.7749,
        "lng": -122.4194,
        "recorded_at": "2026-12-19T20:00:00Z"
    });
    ws.send(Message::Text(valid.to_string().into()))
        .await
        .unwrap();
    ws.send(Message::Text("{not-json".into())).await.unwrap();

    // Wait for error frame so both frames have been processed
    let _err_frame = tokio::time::timeout(Duration::from_secs(3), ws.next())
        .await
        .unwrap()
        .unwrap()
        .unwrap();

    let body = http_get_text(addr, "/metrics").await;
    assert!(
        body.contains("lodestar_ws_frames_total{outcome=\"ok\"} 1\n"),
        "{body}"
    );
    assert!(
        body.contains("lodestar_ws_frames_total{outcome=\"error\"} 1\n"),
        "{body}"
    );
    assert!(
        body.contains("lodestar_ws_frame_duration_seconds_count 2\n"),
        "{body}"
    );
    assert!(
        body.contains("lodestar_errors_total{kind=\"invalid_message\"} 1\n"),
        "{body}"
    );

    // Disconnect WebSocket and verify gauge drops back to 0
    ws.close(None).await.unwrap();
    drop(ws);
    let mut dropped = false;
    for _ in 0..20 {
        let body = http_get_text(addr, "/metrics").await;
        if body.contains("lodestar_active_websockets 0\n") {
            dropped = true;
            break;
        }
        tokio::time::sleep(Duration::from_millis(25)).await;
    }
    assert!(
        dropped,
        "expected lodestar_active_websockets to return to 0"
    );

    // Also verify HTTP latency histogram and HTTP domain error counter
    let app = build_router(ExcursionStore::new());
    let bad_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/v1/excursions")
                .header("content-type", "application/json")
                .body(Body::from(json!({ "display_name": "   " }).to_string()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(bad_resp.status(), StatusCode::BAD_REQUEST);

    let (_, _, body) = scrape_metrics(app).await;
    assert!(
        body.contains("lodestar_errors_total{kind=\"invalid_display_name\"} 1\n"),
        "{body}"
    );
    assert!(
        body.contains("lodestar_http_request_duration_seconds_count{route=\"/v1/excursions\"} 1\n"),
        "{body}"
    );
    assert!(
        body.contains("lodestar_http_requests_total{route=\"/v1/excursions\",status=\"400\"} 1\n"),
        "{body}"
    );
}

#[tokio::test]
async fn metrics_tracks_coarse_cf_ipcountry_and_never_leaks_pii() {
    let app = build_router_with_config(
        ExcursionStore::new(),
        HttpConfig {
            trust_proxy_headers: true,
        },
    );

    // Valid lowercase ISO country code is normalized to uppercase
    let create_resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/v1/excursions")
                .header("content-type", "application/json")
                .header("cf-ipcountry", "de")
                .header("cf-connecting-ip", "203.0.113.42")
                .body(Body::from(json!({ "display_name": "Alex" }).to_string()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(create_resp.status(), StatusCode::CREATED);
    let create_bytes = create_resp.into_body().collect().await.unwrap().to_bytes();
    let created: serde_json::Value = serde_json::from_slice(&create_bytes).unwrap();
    let session_token = created["session_token"].as_str().unwrap().to_string();

    // Cloudflare special code T1 is accepted; malformed / injection values fall back to "unknown"
    let _ = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/healthz")
                .header("cf-ipcountry", "T1")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    let _ = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/healthz")
                .header("cf-ipcountry", "203.0.113.99")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();

    let (_, _, body) = scrape_metrics(app).await;
    assert!(
        body.contains("lodestar_requests_by_country_total{country=\"DE\"} 1\n"),
        "{body}"
    );
    assert!(
        body.contains("lodestar_requests_by_country_total{country=\"T1\"} 1\n"),
        "{body}"
    );
    assert!(
        body.contains("lodestar_requests_by_country_total{country=\"unknown\"} 1\n"),
        "{body}"
    );
    // Zero-PII checks
    assert!(!body.contains("203.0.113.42"), "raw IP leaked in metrics");
    assert!(!body.contains("203.0.113.99"), "malformed header leaked");
    assert!(!body.contains(&session_token), "session_token leaked");
    assert!(!body.contains("Alex"), "display_name leaked");

    // When trust_proxy_headers is false, spoofed CF-IPCountry is ignored
    let untrusted = build_router(ExcursionStore::new());
    let _ = untrusted
        .clone()
        .oneshot(
            Request::builder()
                .uri("/healthz")
                .header("cf-ipcountry", "FR")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    let (_, _, untrusted_body) = scrape_metrics(untrusted).await;
    assert!(
        !untrusted_body.contains("country=\"FR\""),
        "untrusted CF-IPCountry must not be counted: {untrusted_body}"
    );
}

#[tokio::test]
async fn metrics_excludes_self_scrapes_clamps_unmatched_routes_and_handles_country_edge_cases() {
    let store = ExcursionStore::new();
    // Creating directly through ExcursionStore must still be reflected in both active and total counts
    let _direct = store.create_excursion("DirectHost").unwrap();
    let app = build_router_with_config(
        store,
        HttpConfig {
            trust_proxy_headers: true,
        },
    );

    // 404 unmatched arbitrary path must be clamped to route="unmatched" (bounded cardinality)
    let not_found = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/does/not/exist/12345")
                .header("cf-ipcountry", " us ")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(not_found.status(), StatusCode::NOT_FOUND);

    // Missing CF-IPCountry under trust_proxy_headers=true counts under "unknown"
    let _ = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/healthz")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();

    // Cloudflare "XX" special code is preserved
    let _ = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/healthz")
                .header("cf-ipcountry", "XX")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();

    // Scrape /metrics twice: self-scrapes must NOT appear in HTTP request or country counters
    let _ = scrape_metrics(app.clone()).await;
    let (_, _, body) = scrape_metrics(app).await;

    assert!(body.contains("lodestar_active_excursions 1\n"), "{body}");
    assert!(
        body.contains("lodestar_excursions_created_total 1\n"),
        "{body}"
    );
    assert!(
        !body.contains("route=\"/metrics\""),
        "/metrics self-scrapes must be excluded: {body}"
    );
    assert!(
        !body.contains("/does/not/exist/12345"),
        "raw unmatched path leaked into metrics: {body}"
    );
    assert!(
        body.contains("lodestar_http_requests_total{route=\"unmatched\",status=\"404\"} 1\n"),
        "{body}"
    );
    assert!(
        body.contains("lodestar_requests_by_country_total{country=\"US\"} 1\n"),
        "{body}"
    );
    assert!(
        body.contains("lodestar_requests_by_country_total{country=\"XX\"} 1\n"),
        "{body}"
    );
    assert!(
        body.contains("lodestar_requests_by_country_total{country=\"unknown\"} 1\n"),
        "{body}"
    );
    assert!(
        body.contains("WebSocket connections"),
        "expected GLOSSARY-compliant help text: {body}"
    );
}

#[tokio::test]
async fn metrics_tracks_unauthorized_ws_and_concurrent_disconnects() {
    let store = ExcursionStore::new();
    let host = store.create_excursion("Alex").unwrap();
    let peer = store
        .join_excursion(&host.join_code, "Sam", store.rate_limit_key("127.0.0.1"))
        .unwrap();
    let addr = spawn_server(store, HttpConfig::default()).await;

    // Unauthorized WS attempt must record error without incrementing active_websockets
    let bad_url = format!("ws://{addr}/v1/excursions/{}/ws", host.excursion_id);
    let mut bad_req = bad_url.into_client_request().unwrap();
    bad_req
        .headers_mut()
        .insert("Authorization", HeaderValue::from_static("Bearer invalid"));
    assert!(tokio_tungstenite::connect_async(bad_req).await.is_err());

    let body = http_get_text(addr, "/metrics").await;
    assert!(body.contains("lodestar_active_websockets 0\n"), "{body}");
    assert!(
        body.contains("lodestar_errors_total{kind=\"unauthorized\"} 1\n"),
        "{body}"
    );

    // Connect two concurrent WebSockets
    let url = format!("ws://{addr}/v1/excursions/{}/ws", host.excursion_id);
    let mut req1 = url.clone().into_client_request().unwrap();
    req1.headers_mut().insert(
        "Authorization",
        HeaderValue::from_str(&format!("Bearer {}", host.session_token)).unwrap(),
    );
    let (mut ws1, _) = tokio_tungstenite::connect_async(req1).await.unwrap();
    let _ = tokio::time::timeout(Duration::from_secs(3), ws1.next())
        .await
        .unwrap();

    let mut req2 = url.into_client_request().unwrap();
    req2.headers_mut().insert(
        "Authorization",
        HeaderValue::from_str(&format!("Bearer {}", peer.session_token)).unwrap(),
    );
    let (mut ws2, _) = tokio_tungstenite::connect_async(req2).await.unwrap();
    let _ = tokio::time::timeout(Duration::from_secs(3), ws2.next())
        .await
        .unwrap();

    let body = http_get_text(addr, "/metrics").await;
    assert!(body.contains("lodestar_active_websockets 2\n"), "{body}");

    // Send invalid_position to verify WS domain error counter
    let bad_pos = json!({
        "v": 1,
        "type": "position_update",
        "lat": 99.0,
        "lng": 0.0,
        "recorded_at": "2026-12-19T20:00:00Z"
    });
    ws1.send(Message::Text(bad_pos.to_string().into()))
        .await
        .unwrap();
    let _ = tokio::time::timeout(Duration::from_secs(3), ws1.next())
        .await
        .unwrap();

    // Drop ws1 abruptly without Close frame, then close ws2 cleanly
    drop(ws1);
    let _ = ws2.close(None).await;
    drop(ws2);

    let mut returned_to_zero = false;
    for _ in 0..30 {
        let body = http_get_text(addr, "/metrics").await;
        if body.contains("lodestar_active_websockets 0\n")
            && body.contains("lodestar_errors_total{kind=\"invalid_position\"} 1\n")
        {
            returned_to_zero = true;
            break;
        }
        tokio::time::sleep(Duration::from_millis(25)).await;
    }
    assert!(
        returned_to_zero,
        "expected active_websockets=0 and invalid_position=1"
    );
}
