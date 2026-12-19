use std::net::SocketAddr;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use axum::body::Body;
use axum::http::{Request, StatusCode};
use chrono::{DateTime, Duration as ChronoDuration, Utc};
use futures_util::StreamExt;
use http_body_util::BodyExt;
use lodestar_backend::{build_router, build_router_with_config, Clock, ExcursionStore, HttpConfig};
use serde_json::{json, Value};
use tokio::net::TcpListener;
use tokio_tungstenite::tungstenite::client::IntoClientRequest;
use tokio_tungstenite::tungstenite::http::HeaderValue;
use tokio_tungstenite::tungstenite::Message;
use tower::ServiceExt;

#[derive(Clone)]
struct FakeClock {
    now: Arc<Mutex<DateTime<Utc>>>,
}

impl FakeClock {
    fn new(start: DateTime<Utc>) -> Self {
        Self {
            now: Arc::new(Mutex::new(start)),
        }
    }

    fn advance(&self, delta: ChronoDuration) {
        *self.now.lock().unwrap() += delta;
    }
}

impl Clock for FakeClock {
    fn now(&self) -> DateTime<Utc> {
        *self.now.lock().unwrap()
    }
}

async fn read_json(response: axum::response::Response) -> Value {
    let bytes = response
        .into_body()
        .collect()
        .await
        .expect("response body")
        .to_bytes();
    serde_json::from_slice(&bytes).expect("valid json body")
}

async fn spawn_server(store: ExcursionStore) -> SocketAddr {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    let app = build_router(store);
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

async fn connect_ws(
    addr: SocketAddr,
    excursion_id: &str,
    bearer_token: &str,
) -> tokio_tungstenite::WebSocketStream<tokio_tungstenite::MaybeTlsStream<tokio::net::TcpStream>> {
    let url = format!("ws://{addr}/v1/excursions/{excursion_id}/ws");
    let mut request = url.into_client_request().unwrap();
    request.headers_mut().insert(
        "Authorization",
        HeaderValue::from_str(&format!("Bearer {bearer_token}")).unwrap(),
    );
    let (stream, _resp) = tokio_tungstenite::connect_async(request)
        .await
        .expect("websocket handshake should succeed");
    stream
}

async fn next_json_frame(
    stream: &mut tokio_tungstenite::WebSocketStream<
        tokio_tungstenite::MaybeTlsStream<tokio::net::TcpStream>,
    >,
) -> Value {
    let frame = tokio::time::timeout(Duration::from_secs(3), stream.next())
        .await
        .expect("timed out waiting for WS frame")
        .expect("stream ended unexpectedly")
        .expect("ws frame ok");
    match frame {
        Message::Text(text) => serde_json::from_str(&text).expect("valid json text frame"),
        other => panic!("expected text frame, got {other:?}"),
    }
}

#[tokio::test]
async fn join_normalizes_crockford_code_with_hyphens_and_lowercase() {
    let store = ExcursionStore::new();
    let created = store.create_excursion("Alex").unwrap();
    let app = build_router(store);

    let formatted = format!(
        "{}-{}",
        created.join_code[0..3].to_lowercase(),
        created.join_code[3..6].to_lowercase()
    );

    let response = app
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/v1/excursions/join")
                .header("content-type", "application/json")
                .body(Body::from(
                    json!({ "join_code": formatted, "display_name": "Sam" }).to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();

    assert_eq!(response.status(), StatusCode::OK);
    let body = read_json(response).await;
    assert_eq!(body["excursion_id"], created.excursion_id.to_string());
    assert!(uuid::Uuid::parse_str(body["participant_id"].as_str().unwrap()).is_ok());
    assert_eq!(body["session_token"].as_str().unwrap().len(), 64);
    assert_eq!(
        body["expires_at"],
        serde_json::to_value(created.expires_at).unwrap()
    );
}

#[tokio::test]
async fn join_enforces_30_participant_cap() {
    let store = ExcursionStore::new();
    let created = store.create_excursion("Host").unwrap();
    let app = build_router(store);

    // 29 more participants reach the 30-participant cap
    for i in 1..30 {
        let resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/excursions/join")
                    .header("content-type", "application/json")
                    .header("fly-client-ip", format!("10.0.0.{i}"))
                    .body(Body::from(
                        json!({ "join_code": created.join_code, "display_name": format!("P{i}") })
                            .to_string(),
                    ))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::OK);
    }

    // 31st participant is rejected with 409 Conflict
    let overflow = app
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/v1/excursions/join")
                .header("content-type", "application/json")
                .header("fly-client-ip", "10.0.0.99")
                .body(Body::from(
                    json!({ "join_code": created.join_code, "display_name": "TooMany" })
                        .to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(overflow.status(), StatusCode::CONFLICT);
}

#[tokio::test]
async fn join_rate_limits_failed_attempts_per_ip_when_proxy_headers_trusted() {
    let app = build_router_with_config(
        ExcursionStore::new(),
        HttpConfig {
            trust_proxy_headers: true,
        },
    );

    for attempt in 0..5 {
        let resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/excursions/join")
                    .header("content-type", "application/json")
                    .header("fly-client-ip", "203.0.113.7")
                    .body(Body::from(
                        json!({ "join_code": "ZZZZZZ", "display_name": "Scout" }).to_string(),
                    ))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(
            resp.status(),
            StatusCode::NOT_FOUND,
            "attempt {attempt} should return 404"
        );
    }

    // 6th attempt from same IP within window is rate-limited
    let blocked = app
        .clone()
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/v1/excursions/join")
                .header("content-type", "application/json")
                .header("fly-client-ip", "203.0.113.7")
                .body(Body::from(
                    json!({ "join_code": "ZZZZZZ", "display_name": "Scout" }).to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(blocked.status(), StatusCode::TOO_MANY_REQUESTS);

    // Different IP is unaffected
    let other_ip = app
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/v1/excursions/join")
                .header("content-type", "application/json")
                .header("fly-client-ip", "203.0.113.8")
                .body(Body::from(
                    json!({ "join_code": "ZZZZZZ", "display_name": "Scout" }).to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(other_ip.status(), StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn ws_rejects_invalid_or_missing_bearer_token() {
    let store = ExcursionStore::new();
    let created = store.create_excursion("Alex").unwrap();
    let addr = spawn_server(store).await;

    let url = format!("ws://{addr}/v1/excursions/{}/ws", created.excursion_id);
    let mut bad_req = url.into_client_request().unwrap();
    bad_req
        .headers_mut()
        .insert("Authorization", HeaderValue::from_static("Bearer deadbeef"));

    let err = tokio_tungstenite::connect_async(bad_req)
        .await
        .expect_err("invalid token must fail WS upgrade");
    match err {
        tokio_tungstenite::tungstenite::Error::Http(resp) => {
            assert_eq!(resp.status(), StatusCode::UNAUTHORIZED);
        }
        other => panic!("expected HTTP 401 error, got {other:?}"),
    }
}

#[tokio::test]
async fn ws_delivers_snapshot_and_broadcasts_participant_joined_to_host() {
    let store = ExcursionStore::new();
    let host = store.create_excursion("Alex").unwrap();
    let addr = spawn_server(store.clone()).await;

    // Host connects and immediately receives Snapshot with only Host
    let mut host_ws = connect_ws(addr, &host.excursion_id.to_string(), &host.session_token).await;
    let host_snapshot = next_json_frame(&mut host_ws).await;
    assert_eq!(host_snapshot["v"], 1);
    assert_eq!(host_snapshot["type"], "snapshot");
    assert_eq!(host_snapshot["excursion_id"], host.excursion_id.to_string());
    assert_eq!(
        host_snapshot["self_participant_id"],
        host.participant_id.to_string()
    );
    let host_roster = host_snapshot["participants"].as_array().unwrap();
    assert_eq!(host_roster.len(), 1);
    assert_eq!(host_roster[0]["display_name"], "Alex");
    assert_eq!(host_roster[0]["is_host"], true);

    // Second participant joins via store/HTTP
    let app = build_router(store);
    let join_resp = app
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/v1/excursions/join")
                .header("content-type", "application/json")
                .body(Body::from(
                    json!({ "join_code": host.join_code, "display_name": "Sam" }).to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(join_resp.status(), StatusCode::OK);
    let joined = read_json(join_resp).await;
    let sam_id = joined["participant_id"].as_str().unwrap();
    let sam_token = joined["session_token"].as_str().unwrap();

    // Host receives live ParticipantJoined event
    let joined_event = next_json_frame(&mut host_ws).await;
    assert_eq!(joined_event["v"], 1);
    assert_eq!(joined_event["type"], "participant_joined");
    assert_eq!(joined_event["participant"]["participant_id"], sam_id);
    assert_eq!(joined_event["participant"]["display_name"], "Sam");
    assert_eq!(joined_event["participant"]["is_host"], false);

    // Sam connects WS and immediately receives Snapshot with both Alex (Host) and Sam
    let mut sam_ws = connect_ws(addr, &host.excursion_id.to_string(), sam_token).await;
    let sam_snapshot = next_json_frame(&mut sam_ws).await;
    assert_eq!(sam_snapshot["v"], 1);
    assert_eq!(sam_snapshot["type"], "snapshot");
    assert_eq!(sam_snapshot["self_participant_id"], sam_id);
    let sam_roster = sam_snapshot["participants"].as_array().unwrap();
    assert_eq!(sam_roster.len(), 2);
    assert!(sam_roster
        .iter()
        .any(|p| p["display_name"] == "Alex" && p["is_host"] == true));
    assert!(sam_roster
        .iter()
        .any(|p| p["display_name"] == "Sam" && p["is_host"] == false));
}

#[tokio::test]
async fn join_ignores_spoofed_proxy_headers_by_default() {
    let app = build_router(ExcursionStore::new());

    for attempt in 0..5 {
        let resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/excursions/join")
                    .header("content-type", "application/json")
                    .header("fly-client-ip", format!("198.51.100.{attempt}"))
                    .header("x-forwarded-for", format!("192.0.2.{attempt}"))
                    .body(Body::from(
                        json!({ "join_code": "ZZZZZZ", "display_name": "Scout" }).to_string(),
                    ))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::NOT_FOUND);
    }

    // Even with a different spoofed header, default config uses peer socket/fallback and blocks.
    let blocked = app
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/v1/excursions/join")
                .header("content-type", "application/json")
                .header("fly-client-ip", "198.51.100.250")
                .body(Body::from(
                    json!({ "join_code": "ZZZZZZ", "display_name": "Scout" }).to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(blocked.status(), StatusCode::TOO_MANY_REQUESTS);
}

#[tokio::test]
async fn join_rejects_non_ascii_code_that_truncates_to_crockford_byte() {
    let store = ExcursionStore::new();
    let created = store.create_excursion("Alex").unwrap();
    let app = build_router(store);

    // Replace the first character with a non-ASCII char whose low byte equals that ASCII char.
    // e.g. 'A' (0x41) -> U+0141 ('Ł'), '0' (0x30) -> U+0130 ('İ').
    let first_byte = created.join_code.as_bytes()[0] as u32;
    let spoofed_char = char::from_u32(0x0100 + first_byte).unwrap();
    let mut spoofed_code = String::new();
    spoofed_code.push(spoofed_char);
    spoofed_code.push_str(&created.join_code[1..]);

    let resp = app
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/v1/excursions/join")
                .header("content-type", "application/json")
                .body(Body::from(
                    json!({ "join_code": spoofed_code, "display_name": "Sam" }).to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(resp.status(), StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn join_and_ws_reject_expired_excursion() {
    let clock = FakeClock::new(
        DateTime::parse_from_rfc3339("2026-12-19T20:00:00Z")
            .unwrap()
            .into(),
    );
    let store = ExcursionStore::with_clock(Arc::new(clock.clone()));
    let host = store.create_excursion("Alex").unwrap();

    // Advance clock to exact expiration boundary (24 hours)
    clock.advance(ChronoDuration::hours(24));

    let app = build_router(store.clone());
    let join_resp = app
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/v1/excursions/join")
                .header("content-type", "application/json")
                .body(Body::from(
                    json!({ "join_code": host.join_code, "display_name": "Sam" }).to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(join_resp.status(), StatusCode::NOT_FOUND);

    let addr = spawn_server(store).await;
    let url = format!("ws://{addr}/v1/excursions/{}/ws", host.excursion_id);
    let mut req = url.into_client_request().unwrap();
    req.headers_mut().insert(
        "Authorization",
        HeaderValue::from_str(&format!("Bearer {}", host.session_token)).unwrap(),
    );
    let err = tokio_tungstenite::connect_async(req)
        .await
        .expect_err("expired excursion must reject WS upgrade");
    match err {
        tokio_tungstenite::tungstenite::Error::Http(resp) => {
            assert_eq!(resp.status(), StatusCode::NOT_FOUND);
        }
        other => panic!("expected HTTP 404 error, got {other:?}"),
    }
}

#[tokio::test]
async fn rate_limit_window_resets_after_expiry() {
    let clock = FakeClock::new(
        DateTime::parse_from_rfc3339("2026-12-19T20:00:00Z")
            .unwrap()
            .into(),
    );
    let store = ExcursionStore::with_clock(Arc::new(clock.clone()));
    let app = build_router(store);

    for _ in 0..5 {
        let resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/excursions/join")
                    .header("content-type", "application/json")
                    .body(Body::from(
                        json!({ "join_code": "ZZZZZZ", "display_name": "Scout" }).to_string(),
                    ))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::NOT_FOUND);
    }

    let blocked = app
        .clone()
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/v1/excursions/join")
                .header("content-type", "application/json")
                .body(Body::from(
                    json!({ "join_code": "ZZZZZZ", "display_name": "Scout" }).to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(blocked.status(), StatusCode::TOO_MANY_REQUESTS);

    // Advance past 60-second window; rate limit resets
    clock.advance(ChronoDuration::seconds(61));

    let allowed_again = app
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/v1/excursions/join")
                .header("content-type", "application/json")
                .body(Body::from(
                    json!({ "join_code": "ZZZZZZ", "display_name": "Scout" }).to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(allowed_again.status(), StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn ws_rejects_missing_authorization_header() {
    let store = ExcursionStore::new();
    let created = store.create_excursion("Alex").unwrap();
    let addr = spawn_server(store).await;

    let url = format!("ws://{addr}/v1/excursions/{}/ws", created.excursion_id);
    let req = url.into_client_request().unwrap();
    let err = tokio_tungstenite::connect_async(req)
        .await
        .expect_err("missing Authorization header must fail WS upgrade");
    match err {
        tokio_tungstenite::tungstenite::Error::Http(resp) => {
            assert_eq!(resp.status(), StatusCode::UNAUTHORIZED);
        }
        other => panic!("expected HTTP 401 error, got {other:?}"),
    }
}
