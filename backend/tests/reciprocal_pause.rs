mod common;

use std::net::SocketAddr;
use std::sync::Arc;
use std::time::Duration;

use common::FakeClock;
use futures_util::{SinkExt, StreamExt};
use lodestar_backend::{build_router, ExcursionStore};
use serde_json::{json, Value};
use tokio::net::TcpListener;
use tokio_tungstenite::tungstenite::client::IntoClientRequest;
use tokio_tungstenite::tungstenite::http::HeaderValue;
use tokio_tungstenite::tungstenite::Message;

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

async fn assert_no_frame(stream: &mut WsStream, wait: Duration) {
    let result = tokio::time::timeout(wait, stream.next()).await;
    assert!(
        result.is_err(),
        "expected no WebSocket frame while paused, but received: {result:?}"
    );
}

#[tokio::test]
async fn paused_participant_receives_no_positions_cannot_broadcast_and_gets_snapshot_on_resume() {
    let clock = FakeClock::new("2026-12-20T11:00:00Z".parse().unwrap());
    let store = ExcursionStore::with_clock(Arc::new(clock));
    let host = store.create_excursion("Alex").unwrap();
    let peer_a = store
        .join_excursion(&host.join_code, "Sam", store.rate_limit_key("127.0.0.1"))
        .unwrap();
    let peer_b = store
        .join_excursion(&host.join_code, "Riley", store.rate_limit_key("127.0.0.2"))
        .unwrap();
    let addr = spawn_server(store).await;

    let mut host_ws = connect_ws(addr, &host.excursion_id.to_string(), &host.session_token).await;
    let mut peer_a_ws = connect_ws(
        addr,
        &peer_a.excursion_id.to_string(),
        &peer_a.session_token,
    )
    .await;
    let mut peer_b_ws = connect_ws(
        addr,
        &peer_b.excursion_id.to_string(),
        &peer_b.session_token,
    )
    .await;

    // Drain initial snapshots
    let _ = next_json_frame(&mut host_ws).await;
    let _ = next_json_frame(&mut peer_a_ws).await;
    let _ = next_json_frame(&mut peer_b_ws).await;

    // Peer A pauses sharing
    let pause_cmd = json!({
        "v": 1,
        "type": "set_paused",
        "paused": true
    });
    peer_a_ws
        .send(Message::Text(pause_cmd.to_string().into()))
        .await
        .unwrap();
    // Give server a moment to process SetPaused
    tokio::time::sleep(Duration::from_millis(30)).await;

    // Host and Peer B continue exchanging Positions
    let host_update = json!({
        "v": 1,
        "type": "position_update",
        "lat": 37.7749,
        "lng": -122.4194,
        "recorded_at": "2026-12-20T11:00:05Z"
    });
    host_ws
        .send(Message::Text(host_update.to_string().into()))
        .await
        .unwrap();

    // Peer B receives Host's PositionBroadcast
    let peer_b_bcast = next_json_frame(&mut peer_b_ws).await;
    assert_eq!(peer_b_bcast["type"], "position_broadcast");
    assert_eq!(
        peer_b_bcast["position"]["target_id"],
        host.participant_id.to_string()
    );

    // Paused Peer A receives ZERO PositionBroadcast frames (strict reciprocity)
    assert_no_frame(&mut peer_a_ws, Duration::from_millis(150)).await;

    // Paused Peer A attempts to send an inbound PositionUpdate -> ignored/rejected, peers see nothing
    let paused_update = json!({
        "v": 1,
        "type": "position_update",
        "lat": 37.8000,
        "lng": -122.4000,
        "recorded_at": "2026-12-20T11:00:06Z"
    });
    peer_a_ws
        .send(Message::Text(paused_update.to_string().into()))
        .await
        .unwrap();
    assert_no_frame(&mut host_ws, Duration::from_millis(150)).await;
    assert_no_frame(&mut peer_b_ws, Duration::from_millis(150)).await;

    // Peer B also sends a Position while Peer A is still paused
    let peer_b_update = json!({
        "v": 1,
        "type": "position_update",
        "lat": 37.7850,
        "lng": -122.4100,
        "recorded_at": "2026-12-20T11:00:07Z"
    });
    peer_b_ws
        .send(Message::Text(peer_b_update.to_string().into()))
        .await
        .unwrap();
    let host_bcast = next_json_frame(&mut host_ws).await;
    assert_eq!(
        host_bcast["position"]["target_id"],
        peer_b.participant_id.to_string()
    );
    assert_no_frame(&mut peer_a_ws, Duration::from_millis(150)).await;

    // Peer A resumes -> immediately receives a fresh Snapshot with Host + Peer B positions (and NOT Peer A's ignored update)
    let resume_cmd = json!({
        "v": 1,
        "type": "set_paused",
        "paused": false
    });
    peer_a_ws
        .send(Message::Text(resume_cmd.to_string().into()))
        .await
        .unwrap();

    let resumed_snap = next_json_frame(&mut peer_a_ws).await;
    assert_eq!(resumed_snap["v"], 1);
    assert_eq!(resumed_snap["type"], "snapshot");
    assert_eq!(resumed_snap["participants"].as_array().unwrap().len(), 3);
    let positions = resumed_snap["positions"].as_array().unwrap();
    assert_eq!(positions.len(), 2);
    assert!(positions
        .iter()
        .any(|p| p["target_id"] == host.participant_id.to_string()));
    assert!(positions
        .iter()
        .any(|p| p["target_id"] == peer_b.participant_id.to_string()));
    assert!(!positions
        .iter()
        .any(|p| p["target_id"] == peer_a.participant_id.to_string()));

    // After resuming, Peer A both sends and receives live PositionBroadcasts again
    let live_update = json!({
        "v": 1,
        "type": "position_update",
        "lat": 37.7900,
        "lng": -122.4150,
        "recorded_at": "2026-12-20T11:00:10Z"
    });
    peer_a_ws
        .send(Message::Text(live_update.to_string().into()))
        .await
        .unwrap();
    let host_sees_a = next_json_frame(&mut host_ws).await;
    assert_eq!(host_sees_a["type"], "position_broadcast");
    assert_eq!(
        host_sees_a["position"]["target_id"],
        peer_a.participant_id.to_string()
    );
}

#[tokio::test]
async fn paused_participant_reconnecting_receives_snapshot_without_peer_positions() {
    let clock = FakeClock::new("2026-12-20T11:00:00Z".parse().unwrap());
    let store = ExcursionStore::with_clock(Arc::new(clock));
    let host = store.create_excursion("Alex").unwrap();
    let peer = store
        .join_excursion(&host.join_code, "Sam", store.rate_limit_key("127.0.0.1"))
        .unwrap();
    let addr = spawn_server(store).await;

    let mut host_ws = connect_ws(addr, &host.excursion_id.to_string(), &host.session_token).await;
    let mut peer_ws = connect_ws(addr, &peer.excursion_id.to_string(), &peer.session_token).await;
    let _ = next_json_frame(&mut host_ws).await;
    let _ = next_json_frame(&mut peer_ws).await;

    // Host publishes a Position
    host_ws
        .send(Message::Text(
            json!({
                "v": 1,
                "type": "position_update",
                "lat": 37.7749,
                "lng": -122.4194,
                "recorded_at": "2026-12-20T11:00:01Z"
            })
            .to_string()
            .into(),
        ))
        .await
        .unwrap();
    let _ = next_json_frame(&mut peer_ws).await;

    // Peer pauses and then reconnects
    peer_ws
        .send(Message::Text(
            json!({ "v": 1, "type": "set_paused", "paused": true })
                .to_string()
                .into(),
        ))
        .await
        .unwrap();
    tokio::time::sleep(Duration::from_millis(30)).await;
    peer_ws.close(None).await.unwrap();
    drop(peer_ws);
    tokio::time::sleep(Duration::from_millis(30)).await;

    let mut peer_reconnected =
        connect_ws(addr, &peer.excursion_id.to_string(), &peer.session_token).await;
    let snap = next_json_frame(&mut peer_reconnected).await;
    assert_eq!(snap["type"], "snapshot");
    assert_eq!(snap["participants"].as_array().unwrap().len(), 2);
    assert_eq!(
        snap["positions"].as_array().unwrap().len(),
        0,
        "paused participant must not receive peer positions on reconnect snapshot"
    );
}

#[tokio::test]
async fn paused_participant_receives_lifecycle_events_and_resume_omits_expired_positions() {
    let clock = FakeClock::new("2026-12-20T11:00:00Z".parse().unwrap());
    let store = ExcursionStore::with_clock(Arc::new(clock.clone()));
    let host = store.create_excursion("Alex").unwrap();
    let peer = store
        .join_excursion(&host.join_code, "Sam", store.rate_limit_key("127.0.0.1"))
        .unwrap();
    let addr = spawn_server(store.clone()).await;

    let mut host_ws = connect_ws(addr, &host.excursion_id.to_string(), &host.session_token).await;
    let mut peer_ws = connect_ws(addr, &peer.excursion_id.to_string(), &peer.session_token).await;
    let _ = next_json_frame(&mut host_ws).await;
    let _ = next_json_frame(&mut peer_ws).await;

    // Peer pauses
    peer_ws
        .send(Message::Text(
            json!({ "v": 1, "type": "set_paused", "paused": true })
                .to_string()
                .into(),
        ))
        .await
        .unwrap();
    tokio::time::sleep(Duration::from_millis(30)).await;

    // Host sends a Position (suppressed to paused Peer)
    host_ws
        .send(Message::Text(
            json!({
                "v": 1,
                "type": "position_update",
                "lat": 37.7749,
                "lng": -122.4194,
                "recorded_at": "2026-12-20T11:00:01Z"
            })
            .to_string()
            .into(),
        ))
        .await
        .unwrap();
    assert_no_frame(&mut peer_ws, Duration::from_millis(120)).await;

    // Lifecycle event (ParticipantJoined) still arrives while paused
    let _late = store
        .join_excursion(&host.join_code, "Riley", store.rate_limit_key("127.0.0.2"))
        .unwrap();
    let joined_ev = next_json_frame(&mut peer_ws).await;
    assert_eq!(joined_ev["type"], "participant_joined");

    // Advance past Position TTL (61m) while both stay connected -> resume Snapshot omits expired Position
    clock.advance(jiff::SignedDuration::from_mins(61));
    peer_ws
        .send(Message::Text(
            json!({ "v": 1, "type": "set_paused", "paused": false })
                .to_string()
                .into(),
        ))
        .await
        .unwrap();
    let resumed_snap = next_json_frame(&mut peer_ws).await;
    assert_eq!(resumed_snap["type"], "snapshot");
    assert_eq!(resumed_snap["positions"].as_array().unwrap().len(), 0);
}
