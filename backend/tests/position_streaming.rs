use std::net::SocketAddr;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use axum::body::Body;
use axum::http::{Request, StatusCode};
use chrono::{DateTime, Duration as ChronoDuration, Utc};
use futures_util::{SinkExt, StreamExt};
use http_body_util::BodyExt;
use lodestar_backend::{build_router, Clock, ExcursionStore};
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

type WsStream =
    tokio_tungstenite::WebSocketStream<tokio_tungstenite::MaybeTlsStream<tokio::net::TcpStream>>;

async fn connect_ws(addr: SocketAddr, excursion_id: &str, bearer_token: &str) -> WsStream {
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

async fn next_json_frame(stream: &mut WsStream) -> Value {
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
async fn position_update_fans_out_to_peer_and_populates_late_joiner_snapshot() {
    let clock = FakeClock::new(
        DateTime::parse_from_rfc3339("2026-12-19T20:00:00Z")
            .unwrap()
            .into(),
    );
    let store = ExcursionStore::with_clock(Arc::new(clock.clone()));
    let host = store.create_excursion("Alex").unwrap();
    let peer = store
        .join_excursion(&host.join_code, "Sam", store.rate_limit_key("127.0.0.1"))
        .unwrap();
    let addr = spawn_server(store.clone()).await;

    let mut host_ws = connect_ws(addr, &host.excursion_id.to_string(), &host.session_token).await;
    let mut peer_ws = connect_ws(addr, &peer.excursion_id.to_string(), &peer.session_token).await;

    // Drain initial snapshots
    let host_snap = next_json_frame(&mut host_ws).await;
    assert_eq!(host_snap["type"], "snapshot");
    assert_eq!(host_snap["positions"].as_array().unwrap().len(), 0);
    let _peer_snap = next_json_frame(&mut peer_ws).await;

    // Host sends a valid PositionUpdate
    let update = json!({
        "v": 1,
        "type": "position_update",
        "lat": 37.7749,
        "lng": -122.4194,
        "alt_m": 42.5,
        "heading_deg": 180.0,
        "accuracy_m": 4.2,
        "recorded_at": "2026-12-19T20:00:00Z"
    });
    host_ws
        .send(Message::Text(update.to_string().into()))
        .await
        .unwrap();

    // Peer receives PositionBroadcast tagged with target_kind = "participant"
    let broadcast = next_json_frame(&mut peer_ws).await;
    assert_eq!(broadcast["v"], 1);
    assert_eq!(broadcast["type"], "position_broadcast");
    let pos = &broadcast["position"];
    assert_eq!(pos["target_id"], host.participant_id.to_string());
    assert_eq!(pos["target_kind"], "participant");
    assert_eq!(pos["lat"], 37.7749);
    assert_eq!(pos["lng"], -122.4194);
    assert_eq!(pos["alt_m"], 42.5);
    assert_eq!(pos["heading_deg"], 180.0);
    assert_eq!(pos["accuracy_m"], 4.2);

    // Late joiner immediately receives Host's latest Position in Snapshot
    let late = store
        .join_excursion(&host.join_code, "Riley", store.rate_limit_key("127.0.0.2"))
        .unwrap();
    let mut late_ws = connect_ws(addr, &late.excursion_id.to_string(), &late.session_token).await;
    let late_snap = next_json_frame(&mut late_ws).await;
    assert_eq!(late_snap["type"], "snapshot");
    let positions = late_snap["positions"].as_array().unwrap();
    assert_eq!(positions.len(), 1);
    assert_eq!(positions[0]["target_id"], host.participant_id.to_string());
    assert_eq!(positions[0]["target_kind"], "participant");
    assert_eq!(positions[0]["lat"], 37.7749);

    // After Position TTL expires (61 minutes), a fresh Snapshot omits stale Position
    clock.advance(ChronoDuration::minutes(61));
    let mut refreshed_ws =
        connect_ws(addr, &late.excursion_id.to_string(), &late.session_token).await;
    let refreshed_snap = next_json_frame(&mut refreshed_ws).await;
    assert_eq!(refreshed_snap["positions"].as_array().unwrap().len(), 0);
}

#[tokio::test]
async fn position_update_rejects_out_of_bounds_coordinates() {
    let store = ExcursionStore::new();
    let host = store.create_excursion("Alex").unwrap();
    let addr = spawn_server(store).await;

    let mut host_ws = connect_ws(addr, &host.excursion_id.to_string(), &host.session_token).await;
    let _snap = next_json_frame(&mut host_ws).await;

    let invalid_lat = json!({
        "v": 1,
        "type": "position_update",
        "lat": 91.0,
        "lng": 10.0,
        "recorded_at": "2026-12-19T20:00:00Z"
    });
    host_ws
        .send(Message::Text(invalid_lat.to_string().into()))
        .await
        .unwrap();

    let err = next_json_frame(&mut host_ws).await;
    assert_eq!(err["v"], 1);
    assert_eq!(err["type"], "error");
    assert_eq!(err["code"], "invalid_position");

    let invalid_lng = json!({
        "v": 1,
        "type": "position_update",
        "lat": 10.0,
        "lng": -181.0,
        "recorded_at": "2026-12-19T20:00:00Z"
    });
    host_ws
        .send(Message::Text(invalid_lng.to_string().into()))
        .await
        .unwrap();

    let err2 = next_json_frame(&mut host_ws).await;
    assert_eq!(err2["type"], "error");
    assert_eq!(err2["code"], "invalid_position");
}

#[tokio::test]
async fn position_update_enforces_per_session_rate_limit() {
    let clock = FakeClock::new(
        DateTime::parse_from_rfc3339("2026-12-19T20:00:00Z")
            .unwrap()
            .into(),
    );
    let store = ExcursionStore::with_clock(Arc::new(clock.clone()));
    let host = store.create_excursion("Alex").unwrap();
    let peer = store
        .join_excursion(&host.join_code, "Sam", store.rate_limit_key("127.0.0.1"))
        .unwrap();
    let addr = spawn_server(store).await;

    let mut host_ws = connect_ws(addr, &host.excursion_id.to_string(), &host.session_token).await;
    let mut peer_ws = connect_ws(addr, &peer.excursion_id.to_string(), &peer.session_token).await;
    let _ = next_json_frame(&mut host_ws).await;
    let _ = next_json_frame(&mut peer_ws).await;

    // 10 updates within 10s succeed and broadcast to peer
    for i in 0..10 {
        let update = json!({
            "v": 1,
            "type": "position_update",
            "lat": 37.0 + (i as f64) * 0.001,
            "lng": -122.0,
            "recorded_at": "2026-12-19T20:00:00Z"
        });
        host_ws
            .send(Message::Text(update.to_string().into()))
            .await
            .unwrap();
        let bcast = next_json_frame(&mut peer_ws).await;
        assert_eq!(bcast["type"], "position_broadcast");
    }

    // 11th update in the same 10s window is rate-limited
    let overflow = json!({
        "v": 1,
        "type": "position_update",
        "lat": 37.5,
        "lng": -122.0,
        "recorded_at": "2026-12-19T20:00:00Z"
    });
    host_ws
        .send(Message::Text(overflow.to_string().into()))
        .await
        .unwrap();

    let err = next_json_frame(&mut host_ws).await;
    assert_eq!(err["v"], 1);
    assert_eq!(err["type"], "error");
    assert_eq!(err["code"], "rate_limited");

    // Advance clock past 10s window; updates succeed again
    clock.advance(ChronoDuration::seconds(11));
    host_ws
        .send(Message::Text(overflow.to_string().into()))
        .await
        .unwrap();
    let bcast = next_json_frame(&mut peer_ws).await;
    assert_eq!(bcast["type"], "position_broadcast");
    assert_eq!(bcast["position"]["lat"], 37.5);
}

#[tokio::test]
async fn structured_logs_never_contain_coordinates_or_session_tokens() {
    use std::io::Write;
    use tracing_subscriber::fmt::MakeWriter;

    #[derive(Clone, Default)]
    struct BufferWriter(Arc<Mutex<Vec<u8>>>);

    struct BufferGuard(Arc<Mutex<Vec<u8>>>);
    impl Write for BufferGuard {
        fn write(&mut self, buf: &[u8]) -> std::io::Result<usize> {
            self.0.lock().unwrap().extend_from_slice(buf);
            Ok(buf.len())
        }
        fn flush(&mut self) -> std::io::Result<()> {
            Ok(())
        }
    }

    impl<'a> MakeWriter<'a> for BufferWriter {
        type Writer = BufferGuard;
        fn make_writer(&'a self) -> Self::Writer {
            BufferGuard(self.0.clone())
        }
    }

    let writer = BufferWriter::default();
    let subscriber = tracing_subscriber::fmt()
        .json()
        .with_writer(writer.clone())
        .finish();

    let _guard = tracing::subscriber::set_default(subscriber);

    let store = ExcursionStore::new();
    let app = build_router(store.clone());

    // Drive real HTTP create + join endpoints so structured tracing events are emitted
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
    let create_bytes = create_resp.into_body().collect().await.unwrap().to_bytes();
    let host: Value = serde_json::from_slice(&create_bytes).unwrap();
    let excursion_id = host["excursion_id"].as_str().unwrap().to_string();
    let join_code = host["join_code"].as_str().unwrap().to_string();
    let host_token = host["session_token"].as_str().unwrap().to_string();

    let join_resp = app
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/v1/excursions/join")
                .header("content-type", "application/json")
                .body(Body::from(
                    json!({ "join_code": join_code, "display_name": "Sam" }).to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(join_resp.status(), StatusCode::OK);
    let join_bytes = join_resp.into_body().collect().await.unwrap().to_bytes();
    let peer: Value = serde_json::from_slice(&join_bytes).unwrap();
    let peer_token = peer["session_token"].as_str().unwrap().to_string();

    let addr = spawn_server(store).await;
    let mut host_ws = connect_ws(addr, &excursion_id, &host_token).await;
    let mut peer_ws = connect_ws(addr, &excursion_id, &peer_token).await;
    let _ = next_json_frame(&mut host_ws).await;
    let _ = next_json_frame(&mut peer_ws).await;

    let update = json!({
        "v": 1,
        "type": "position_update",
        "lat": 47.60621,
        "lng": -122.33207,
        "alt_m": 123.4,
        "recorded_at": "2026-12-19T20:00:00Z"
    });
    host_ws
        .send(Message::Text(update.to_string().into()))
        .await
        .unwrap();
    let _ = next_json_frame(&mut peer_ws).await;

    let logs = String::from_utf8(writer.0.lock().unwrap().clone()).unwrap();
    assert!(!logs.is_empty(), "expected non-empty structured logs");
    assert!(logs.contains("excursion created"), "missing create log");
    assert!(
        logs.contains("participant joined excursion"),
        "missing join log"
    );
    assert!(!logs.contains("47.60621"), "logs leaked latitude: {logs}");
    assert!(
        !logs.contains("-122.33207"),
        "logs leaked longitude: {logs}"
    );
    assert!(!logs.contains(&host_token), "logs leaked host token");
    assert!(!logs.contains(&peer_token), "logs leaked peer token");
}

#[tokio::test]
async fn malformed_frames_count_toward_ws_rate_limit() {
    let clock = FakeClock::new(
        DateTime::parse_from_rfc3339("2026-12-19T20:00:00Z")
            .unwrap()
            .into(),
    );
    let store = ExcursionStore::with_clock(Arc::new(clock));
    let host = store.create_excursion("Alex").unwrap();
    let addr = spawn_server(store).await;

    let mut host_ws = connect_ws(addr, &host.excursion_id.to_string(), &host.session_token).await;
    let _ = next_json_frame(&mut host_ws).await;

    for _ in 0..10 {
        host_ws
            .send(Message::Text("{not-json".into()))
            .await
            .unwrap();
        let err = next_json_frame(&mut host_ws).await;
        assert_eq!(err["code"], "invalid_message");
    }

    host_ws
        .send(Message::Text("{not-json".into()))
        .await
        .unwrap();
    let rate_err = next_json_frame(&mut host_ws).await;
    assert_eq!(rate_err["code"], "rate_limited");
}
