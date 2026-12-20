mod common;

use std::net::SocketAddr;
use std::sync::Arc;
use std::time::Duration;

use common::FakeClock;
use futures_util::{SinkExt, StreamExt};
use jiff::SignedDuration;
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

async fn try_connect_ws(
    addr: SocketAddr,
    excursion_id: &str,
    bearer_token: &str,
) -> Result<WsStream, tokio_tungstenite::tungstenite::Error> {
    let url = format!("ws://{addr}/v1/excursions/{excursion_id}/ws");
    let mut request = url.into_client_request().unwrap();
    request.headers_mut().insert(
        "Authorization",
        HeaderValue::from_str(&format!("Bearer {bearer_token}")).unwrap(),
    );
    let (stream, _resp) = tokio_tungstenite::connect_async(request).await?;
    Ok(stream)
}

async fn connect_ws(addr: SocketAddr, excursion_id: &str, bearer_token: &str) -> WsStream {
    try_connect_ws(addr, excursion_id, bearer_token)
        .await
        .expect("websocket handshake should succeed")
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
async fn disconnected_participant_survives_grace_window_and_receives_snapshot_on_reconnect() {
    let clock = FakeClock::new("2026-12-20T10:00:00Z".parse().unwrap());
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

    // Peer sends a Position before entering a cellular dead zone
    let peer_pos = json!({
        "v": 1,
        "type": "position_update",
        "lat": 37.7749,
        "lng": -122.4194,
        "recorded_at": "2026-12-20T10:00:00Z"
    });
    peer_ws
        .send(Message::Text(peer_pos.to_string().into()))
        .await
        .unwrap();
    let _ = next_json_frame(&mut host_ws).await;

    // Peer disconnects (dead zone)
    peer_ws.close(None).await.unwrap();
    drop(peer_ws);
    // Allow server task to observe close and run Drop
    tokio::time::sleep(Duration::from_millis(50)).await;

    // 20 minutes pass (within the 30-60 minute grace window)
    clock.advance(SignedDuration::from_mins(20));

    // Host moves while Peer is offline
    let host_pos = json!({
        "v": 1,
        "type": "position_update",
        "lat": 37.7850,
        "lng": -122.4094,
        "recorded_at": "2026-12-20T10:20:00Z"
    });
    host_ws
        .send(Message::Text(host_pos.to_string().into()))
        .await
        .unwrap();

    // Observer joining/reconnecting still sees offline Peer and their last-known Position
    let mut host_check_ws =
        connect_ws(addr, &host.excursion_id.to_string(), &host.session_token).await;
    let check_snap = next_json_frame(&mut host_check_ws).await;
    assert_eq!(check_snap["participants"].as_array().unwrap().len(), 2);
    let check_positions = check_snap["positions"].as_array().unwrap();
    assert!(
        check_positions
            .iter()
            .any(|p| p["target_id"] == peer.participant_id.to_string()),
        "offline peer position should remain visible during grace window"
    );
    host_check_ws.close(None).await.unwrap();

    // Peer reconnects with same session_token and immediately gets a fresh Snapshot
    let mut peer_reconnected =
        connect_ws(addr, &peer.excursion_id.to_string(), &peer.session_token).await;
    let snap = next_json_frame(&mut peer_reconnected).await;
    assert_eq!(snap["type"], "snapshot");
    assert_eq!(snap["participants"].as_array().unwrap().len(), 2);
    let positions = snap["positions"].as_array().unwrap();
    assert_eq!(positions.len(), 2);
    let host_pos_in_snap = positions
        .iter()
        .find(|p| p["target_id"] == host.participant_id.to_string())
        .expect("host position should be in reconnect snapshot");
    assert_eq!(host_pos_in_snap["lat"], 37.7850);
    assert_eq!(
        host_pos_in_snap["server_received_at"],
        "2026-12-20T10:20:00Z"
    );
}

#[tokio::test]
async fn disconnected_participant_is_evicted_after_grace_window_expires() {
    let clock = FakeClock::new("2026-12-20T10:00:00Z".parse().unwrap());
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

    let peer_pos = json!({
        "v": 1,
        "type": "position_update",
        "lat": 37.7749,
        "lng": -122.4194,
        "recorded_at": "2026-12-20T10:00:00Z"
    });
    peer_ws
        .send(Message::Text(peer_pos.to_string().into()))
        .await
        .unwrap();
    let _ = next_json_frame(&mut host_ws).await;

    // Peer disconnects
    peer_ws.close(None).await.unwrap();
    drop(peer_ws);
    tokio::time::sleep(Duration::from_millis(50)).await;

    // Advance past the 45-minute grace window (e.g. 46 minutes)
    clock.advance(SignedDuration::from_mins(46));

    // Host reconnect/snapshot no longer sees evicted Peer or Peer's Position
    let mut host_check_ws =
        connect_ws(addr, &host.excursion_id.to_string(), &host.session_token).await;
    let snap = next_json_frame(&mut host_check_ws).await;
    let participants = snap["participants"].as_array().unwrap();
    assert_eq!(participants.len(), 1);
    assert_eq!(
        participants[0]["participant_id"],
        host.participant_id.to_string()
    );
    assert_eq!(snap["positions"].as_array().unwrap().len(), 0);

    // Expired Peer attempting to reconnect with old session_token is rejected
    let err = try_connect_ws(addr, &peer.excursion_id.to_string(), &peer.session_token)
        .await
        .expect_err("expired participant reconnect must be rejected");
    match err {
        tokio_tungstenite::tungstenite::Error::Http(resp) => {
            assert!(
                resp.status() == 401 || resp.status() == 404,
                "expected 401 or 404, got {}",
                resp.status()
            );
        }
        other => panic!("expected HTTP rejection, got {other:?}"),
    }
}

#[tokio::test]
async fn overlapping_reconnect_before_old_socket_closes_does_not_mark_participant_offline() {
    let clock = FakeClock::new("2026-12-20T10:00:00Z".parse().unwrap());
    let store = ExcursionStore::with_clock(Arc::new(clock.clone()));
    let host = store.create_excursion("Alex").unwrap();
    let peer = store
        .join_excursion(&host.join_code, "Sam", store.rate_limit_key("127.0.0.1"))
        .unwrap();
    let addr = spawn_server(store.clone()).await;

    let mut host_ws = connect_ws(addr, &host.excursion_id.to_string(), &host.session_token).await;
    let _ = next_json_frame(&mut host_ws).await;

    let mut old_ws = connect_ws(addr, &peer.excursion_id.to_string(), &peer.session_token).await;
    let _ = next_json_frame(&mut old_ws).await;

    // New socket connects before old half-open socket closes
    let mut new_ws = connect_ws(addr, &peer.excursion_id.to_string(), &peer.session_token).await;
    let _ = next_json_frame(&mut new_ws).await;

    // Old socket closes
    old_ws.close(None).await.unwrap();
    drop(old_ws);
    tokio::time::sleep(Duration::from_millis(50)).await;

    // Advance 50 minutes while host_ws and new_ws are still connected
    clock.advance(SignedDuration::from_mins(50));

    // Peer is still connected and NOT evicted
    let mut host_check_ws =
        connect_ws(addr, &host.excursion_id.to_string(), &host.session_token).await;
    let snap = next_json_frame(&mut host_check_ws).await;
    assert_eq!(snap["participants"].as_array().unwrap().len(), 2);
}

#[tokio::test]
async fn expired_offline_participant_frees_slot_when_excursion_was_full() {
    let clock = FakeClock::new("2026-12-20T10:00:00Z".parse().unwrap());
    let store = ExcursionStore::with_clock(Arc::new(clock.clone()));
    let host = store.create_excursion("Host").unwrap();
    let addr = spawn_server(store.clone()).await;
    let mut host_ws = connect_ws(addr, &host.excursion_id.to_string(), &host.session_token).await;
    let _ = next_json_frame(&mut host_ws).await;

    // Fill Excursion to MAX_PARTICIPANTS (30 total)
    let mut first_peer = None;
    for i in 1..30 {
        let joined = store
            .join_excursion(
                &host.join_code,
                &format!("Peer{i}"),
                store.rate_limit_key(&format!("10.0.0.{i}")),
            )
            .unwrap();
        if i == 1 {
            first_peer = Some(joined);
        }
    }
    let first_peer = first_peer.unwrap();

    // Excursion is full -> 31st join fails
    assert!(store
        .join_excursion(
            &host.join_code,
            "Overflow",
            store.rate_limit_key("10.0.1.1")
        )
        .is_err());

    // First peer connects then disconnects, and grace window expires
    let mut peer_ws = connect_ws(
        addr,
        &first_peer.excursion_id.to_string(),
        &first_peer.session_token,
    )
    .await;
    let _ = next_json_frame(&mut peer_ws).await;
    peer_ws.close(None).await.unwrap();
    drop(peer_ws);
    tokio::time::sleep(Duration::from_millis(50)).await;

    clock.advance(SignedDuration::from_mins(46));

    // New participant can now join because the expired offline slot was pruned
    let replacement = store
        .join_excursion(
            &host.join_code,
            "Replacement",
            store.rate_limit_key("10.0.1.2"),
        )
        .expect("join should succeed after expired offline participant is pruned");
    assert_eq!(replacement.excursion_id, host.excursion_id);
}
