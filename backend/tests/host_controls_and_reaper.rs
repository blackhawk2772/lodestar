mod common;

use std::net::SocketAddr;
use std::sync::Arc;
use std::time::Duration;

use axum::body::Body;
use axum::http::{Request, StatusCode};
use common::FakeClock;
use futures_util::{SinkExt, StreamExt};
use http_body_util::BodyExt;
use jiff::{SignedDuration, Timestamp};
use lodestar_backend::{build_router, ExcursionStore};
use serde_json::{json, Value};
use tokio::net::TcpListener;
use tokio_tungstenite::tungstenite::client::IntoClientRequest;
use tokio_tungstenite::tungstenite::http::HeaderValue;
use tokio_tungstenite::tungstenite::Message;
use tower::ServiceExt;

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

async fn post_authed(app: &axum::Router, uri: &str, token: &str) -> (StatusCode, Value) {
    let resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method("POST")
                .uri(uri)
                .header("authorization", format!("Bearer {token}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    let status = resp.status();
    let bytes = resp.into_body().collect().await.unwrap().to_bytes();
    let body = if bytes.is_empty() {
        Value::Null
    } else {
        serde_json::from_slice(&bytes).unwrap_or(Value::Null)
    };
    (status, body)
}

#[tokio::test]
async fn host_can_rotate_code_without_disconnecting_peers_and_non_host_gets_403() {
    let clock = FakeClock::new("2026-12-20T12:00:00Z".parse().unwrap());
    let store = ExcursionStore::with_clock(Arc::new(clock));
    let app = build_router(store.clone());
    let host = store.create_excursion("Alex").unwrap();
    let peer = store
        .join_excursion(&host.join_code, "Sam", store.rate_limit_key("10.0.0.1"))
        .unwrap();
    let addr = spawn_server(store.clone()).await;

    let mut host_ws = connect_ws(addr, &host.excursion_id.to_string(), &host.session_token).await;
    let mut peer_ws = connect_ws(addr, &peer.excursion_id.to_string(), &peer.session_token).await;
    let _ = next_json_frame(&mut host_ws).await;
    let _ = next_json_frame(&mut peer_ws).await;

    // Non-Host receives 403 Forbidden on all Host-only endpoints
    for action in ["rotate-code", "extend", "end"] {
        let (status, _) = post_authed(
            &app,
            &format!("/v1/excursions/{}/{action}", host.excursion_id),
            &peer.session_token,
        )
        .await;
        assert_eq!(status, StatusCode::FORBIDDEN, "expected 403 for {action}");
    }

    // Host rotates join code
    let (status, body) = post_authed(
        &app,
        &format!("/v1/excursions/{}/rotate-code", host.excursion_id),
        &host.session_token,
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let new_code = body["join_code"].as_str().unwrap().to_string();
    assert_eq!(new_code.len(), 6);
    assert_ne!(new_code, host.join_code);

    // Old code no longer works; new code works
    assert!(store
        .join_excursion(&host.join_code, "Old", store.rate_limit_key("10.0.0.2"))
        .is_err());
    let late = store
        .join_excursion(&new_code, "Riley", store.rate_limit_key("10.0.0.3"))
        .expect("join with rotated code should succeed");
    assert_eq!(late.excursion_id, host.excursion_id);

    // Drain ParticipantJoined for Riley on peer_ws, then verify existing WS stays live
    let joined = next_json_frame(&mut peer_ws).await;
    assert_eq!(joined["type"], "participant_joined");

    host_ws
        .send(Message::Text(
            json!({
                "v": 1,
                "type": "position_update",
                "lat": 37.7749,
                "lng": -122.4194,
                "recorded_at": "2026-12-20T12:00:05Z"
            })
            .to_string()
            .into(),
        ))
        .await
        .unwrap();
    let bcast = next_json_frame(&mut peer_ws).await;
    assert_eq!(bcast["type"], "position_broadcast");
}

#[tokio::test]
async fn host_can_extend_and_end_excursion_broadcasting_excursion_ended() {
    let clock = FakeClock::new("2026-12-20T12:00:00Z".parse().unwrap());
    let store = ExcursionStore::with_clock(Arc::new(clock));
    let app = build_router(store.clone());
    let host = store.create_excursion("Alex").unwrap();
    let peer = store
        .join_excursion(&host.join_code, "Sam", store.rate_limit_key("10.0.0.1"))
        .unwrap();
    let addr = spawn_server(store.clone()).await;

    let mut peer_ws = connect_ws(addr, &peer.excursion_id.to_string(), &peer.session_token).await;
    let _ = next_json_frame(&mut peer_ws).await;

    // Host extends Excursion by 24h
    let (status, body) = post_authed(
        &app,
        &format!("/v1/excursions/{}/extend", host.excursion_id),
        &host.session_token,
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let extended_at: Timestamp = body["expires_at"].as_str().unwrap().parse().unwrap();
    assert!(extended_at > host.expires_at);

    // Host ends Excursion early -> broadcasts ExcursionEnded and removes from RAM
    let (status, _) = post_authed(
        &app,
        &format!("/v1/excursions/{}/end", host.excursion_id),
        &host.session_token,
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    let ended = next_json_frame(&mut peer_ws).await;
    assert_eq!(ended["v"], 1);
    assert_eq!(ended["type"], "excursion_ended");
    assert_eq!(ended["excursion_id"], host.excursion_id.to_string());

    assert_eq!(store.excursion_counts().0, 0);
    assert!(store
        .join_excursion(&host.join_code, "Late", store.rate_limit_key("10.0.0.2"))
        .is_err());
}

#[tokio::test]
async fn leave_broadcasts_participant_left_promotes_earliest_host_and_evicts_when_empty() {
    let clock = FakeClock::new("2026-12-20T12:00:00Z".parse().unwrap());
    let store = ExcursionStore::with_clock(Arc::new(clock.clone()));
    let app = build_router(store.clone());

    let host = store.create_excursion("Alex").unwrap();
    clock.advance(SignedDuration::from_mins(1));
    let peer_a = store
        .join_excursion(&host.join_code, "Sam", store.rate_limit_key("10.0.0.1"))
        .unwrap();
    clock.advance(SignedDuration::from_mins(1));
    let peer_b = store
        .join_excursion(&host.join_code, "Riley", store.rate_limit_key("10.0.0.2"))
        .unwrap();

    let addr = spawn_server(store.clone()).await;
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
    let _ = next_json_frame(&mut peer_a_ws).await;
    let _ = next_json_frame(&mut peer_b_ws).await;

    // Host leaves -> ParticipantLeft(host) + HostChanged(peer_a)
    let (status, _) = post_authed(
        &app,
        &format!("/v1/excursions/{}/leave", host.excursion_id),
        &host.session_token,
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    let a_ev1 = next_json_frame(&mut peer_a_ws).await;
    let a_ev2 = next_json_frame(&mut peer_a_ws).await;
    assert_eq!(a_ev1["type"], "participant_left");
    assert_eq!(a_ev1["participant_id"], host.participant_id.to_string());
    assert_eq!(a_ev2["type"], "host_changed");
    assert_eq!(
        a_ev2["host_participant_id"],
        peer_a.participant_id.to_string()
    );

    let b_ev1 = next_json_frame(&mut peer_b_ws).await;
    let b_ev2 = next_json_frame(&mut peer_b_ws).await;
    assert_eq!(b_ev1["type"], "participant_left");
    assert_eq!(b_ev2["type"], "host_changed");
    assert_eq!(
        b_ev2["host_participant_id"],
        peer_a.participant_id.to_string()
    );

    // Promoted Host (peer_a) can now call Host-only rotate-code; peer_b still gets 403
    let (status_a, _) = post_authed(
        &app,
        &format!("/v1/excursions/{}/rotate-code", host.excursion_id),
        &peer_a.session_token,
    )
    .await;
    assert_eq!(status_a, StatusCode::OK);

    let (status_b, _) = post_authed(
        &app,
        &format!("/v1/excursions/{}/rotate-code", host.excursion_id),
        &peer_b.session_token,
    )
    .await;
    assert_eq!(status_b, StatusCode::FORBIDDEN);

    // Remaining participants leave -> Excursion evicted when empty
    let (status, _) = post_authed(
        &app,
        &format!("/v1/excursions/{}/leave", host.excursion_id),
        &peer_b.session_token,
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    let left_b = next_json_frame(&mut peer_a_ws).await;
    assert_eq!(left_b["type"], "participant_left");
    assert_eq!(left_b["participant_id"], peer_b.participant_id.to_string());

    let (status, _) = post_authed(
        &app,
        &format!("/v1/excursions/{}/leave", host.excursion_id),
        &peer_a.session_token,
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    assert_eq!(store.excursion_counts().0, 0);
}

#[tokio::test]
async fn ttl_reaper_evicts_expired_positions_participants_and_excursions_deterministically() {
    let clock = FakeClock::new("2026-12-20T12:00:00Z".parse().unwrap());
    let store = ExcursionStore::with_clock(Arc::new(clock.clone()));
    let host = store.create_excursion("Alex").unwrap();
    let peer = store
        .join_excursion(&host.join_code, "Sam", store.rate_limit_key("10.0.0.1"))
        .unwrap();
    let addr = spawn_server(store.clone()).await;

    let mut host_ws = connect_ws(addr, &host.excursion_id.to_string(), &host.session_token).await;
    let mut peer_ws = connect_ws(addr, &peer.excursion_id.to_string(), &peer.session_token).await;
    let _ = next_json_frame(&mut host_ws).await;
    let _ = next_json_frame(&mut peer_ws).await;

    // Both publish Positions, then Peer disconnects
    peer_ws
        .send(Message::Text(
            json!({
                "v": 1,
                "type": "position_update",
                "lat": 37.77,
                "lng": -122.41,
                "recorded_at": "2026-12-20T12:00:00Z"
            })
            .to_string()
            .into(),
        ))
        .await
        .unwrap();
    let _ = next_json_frame(&mut host_ws).await;

    host_ws
        .send(Message::Text(
            json!({
                "v": 1,
                "type": "position_update",
                "lat": 37.78,
                "lng": -122.42,
                "recorded_at": "2026-12-20T12:00:00Z"
            })
            .to_string()
            .into(),
        ))
        .await
        .unwrap();
    let _ = next_json_frame(&mut peer_ws).await;

    peer_ws.close(None).await.unwrap();
    drop(peer_ws);
    tokio::time::sleep(Duration::from_millis(50)).await;

    // Advance 46m -> reaper evicts disconnected Peer + Peer's Position and broadcasts ParticipantLeft
    clock.advance(SignedDuration::from_mins(46));
    let summary1 = store.reap_expired();
    assert_eq!(summary1.expired_participants, 1);
    assert_eq!(summary1.expired_excursions, 0);

    let left = next_json_frame(&mut host_ws).await;
    assert_eq!(left["type"], "participant_left");
    assert_eq!(left["participant_id"], peer.participant_id.to_string());

    // Advance another 16m (62m total since Host's Position) -> reaper evicts Host's stale Position
    clock.advance(SignedDuration::from_mins(16));
    let summary2 = store.reap_expired();
    assert_eq!(summary2.expired_positions, 1);
    assert_eq!(summary2.expired_excursions, 0);

    // Advance 24h -> reaper evicts expired Excursion from RAM and broadcasts ExcursionEnded
    clock.advance(SignedDuration::from_hours(24));
    let summary3 = store.reap_expired();
    assert_eq!(summary3.expired_excursions, 1);
    assert_eq!(store.excursion_counts().0, 0);
    let ended = next_json_frame(&mut host_ws).await;
    assert_eq!(ended["type"], "excursion_ended");
    assert_eq!(ended["excursion_id"], host.excursion_id.to_string());
}

#[tokio::test]
async fn leave_with_open_websocket_closes_socket_and_stops_position_broadcasts() {
    let clock = FakeClock::new("2026-12-20T12:00:00Z".parse().unwrap());
    let store = ExcursionStore::with_clock(Arc::new(clock));
    let app = build_router(store.clone());
    let host = store.create_excursion("Alex").unwrap();
    let peer = store
        .join_excursion(&host.join_code, "Sam", store.rate_limit_key("10.0.0.1"))
        .unwrap();
    let addr = spawn_server(store).await;

    let mut host_ws = connect_ws(addr, &host.excursion_id.to_string(), &host.session_token).await;
    let mut peer_ws = connect_ws(addr, &peer.excursion_id.to_string(), &peer.session_token).await;
    let _ = next_json_frame(&mut host_ws).await;
    let _ = next_json_frame(&mut peer_ws).await;

    // Peer calls /leave while keeping peer_ws open
    let (status, _) = post_authed(
        &app,
        &format!("/v1/excursions/{}/leave", host.excursion_id),
        &peer.session_token,
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    // Host sends a live Position update after Peer left
    host_ws
        .send(Message::Text(
            json!({
                "v": 1,
                "type": "position_update",
                "lat": 37.7749,
                "lng": -122.4194,
                "recorded_at": "2026-12-20T12:00:05Z"
            })
            .to_string()
            .into(),
        ))
        .await
        .unwrap();

    // Departed peer's open socket must close and NEVER receive Host's PositionBroadcast
    loop {
        match tokio::time::timeout(Duration::from_secs(2), peer_ws.next()).await {
            Ok(Some(Ok(Message::Text(txt)))) => {
                panic!("departed participant must not receive text frame: {txt}");
            }
            Ok(Some(Ok(Message::Close(_)))) | Ok(None) => break,
            Ok(Some(Ok(_))) => continue,
            other => panic!("unexpected ws state after leave: {other:?}"),
        }
    }
}

#[tokio::test]
async fn eager_pruning_promotes_host_and_evicts_empty_excursion_and_extend_clamps_72h() {
    let clock = FakeClock::new("2026-12-20T12:00:00Z".parse().unwrap());
    let store = ExcursionStore::with_clock(Arc::new(clock.clone()));
    let app = build_router(store.clone());
    let host = store.create_excursion("Alex").unwrap();
    clock.advance(SignedDuration::from_mins(1));
    let peer = store
        .join_excursion(&host.join_code, "Sam", store.rate_limit_key("10.0.0.1"))
        .unwrap();
    let addr = spawn_server(store.clone()).await;

    let mut host_ws = connect_ws(addr, &host.excursion_id.to_string(), &host.session_token).await;
    let mut peer_ws = connect_ws(addr, &peer.excursion_id.to_string(), &peer.session_token).await;
    let _ = next_json_frame(&mut host_ws).await;
    let _ = next_json_frame(&mut peer_ws).await;

    // Multiple extends clamp at now + 72h
    for _ in 0..5 {
        let (st, _) = post_authed(
            &app,
            &format!("/v1/excursions/{}/extend", host.excursion_id),
            &host.session_token,
        )
        .await;
        assert_eq!(st, StatusCode::OK);
    }
    let (st, ext_body) = post_authed(
        &app,
        &format!("/v1/excursions/{}/extend", host.excursion_id),
        &host.session_token,
    )
    .await;
    assert_eq!(st, StatusCode::OK);
    let clamped: Timestamp = ext_body["expires_at"].as_str().unwrap().parse().unwrap();
    let expected_cap = "2026-12-20T12:01:00Z"
        .parse::<Timestamp>()
        .unwrap()
        .checked_add(SignedDuration::from_hours(72))
        .unwrap();
    assert_eq!(clamped, expected_cap);

    // Host disconnects and grace expires BEFORE reaper runs
    host_ws.close(None).await.unwrap();
    drop(host_ws);
    tokio::time::sleep(Duration::from_millis(50)).await;
    clock.advance(SignedDuration::from_mins(46));

    // Grace-expired Host cannot invoke Host controls (reconciles + rejects with 401)
    let (st_expired_host, _) = post_authed(
        &app,
        &format!("/v1/excursions/{}/rotate-code", host.excursion_id),
        &host.session_token,
    )
    .await;
    assert_eq!(st_expired_host, StatusCode::UNAUTHORIZED);

    // Peer (still connected) was auto-promoted to Host during eager reconciliation!
    let ev1 = next_json_frame(&mut peer_ws).await;
    let ev2 = next_json_frame(&mut peer_ws).await;
    assert_eq!(ev1["type"], "participant_left");
    assert_eq!(ev2["type"], "host_changed");
    assert_eq!(ev2["host_participant_id"], peer.participant_id.to_string());

    // Promoted Peer can now rotate code
    let (st_peer_host, _) = post_authed(
        &app,
        &format!("/v1/excursions/{}/rotate-code", host.excursion_id),
        &peer.session_token,
    )
    .await;
    assert_eq!(st_peer_host, StatusCode::OK);

    // Last peer disconnects and grace expires -> Excursion is evicted cleanly
    peer_ws.close(None).await.unwrap();
    drop(peer_ws);
    tokio::time::sleep(Duration::from_millis(50)).await;
    clock.advance(SignedDuration::from_mins(46));

    let summary = store.reap_expired();
    assert_eq!(summary.expired_participants, 1);
    assert_eq!(summary.expired_excursions, 1);
    assert_eq!(store.excursion_counts().0, 0);
}

#[tokio::test]
async fn http_control_on_expired_excursion_broadcasts_excursion_ended_before_reaper_runs() {
    let clock = FakeClock::new("2026-12-20T12:00:00Z".parse().unwrap());
    let store = ExcursionStore::with_clock(Arc::new(clock.clone()));
    let app = build_router(store.clone());
    let host = store.create_excursion("Alex").unwrap();
    let addr = spawn_server(store).await;

    let mut host_ws = connect_ws(addr, &host.excursion_id.to_string(), &host.session_token).await;
    let _ = next_json_frame(&mut host_ws).await;

    // Advance past 24h TTL without invoking reap_expired()
    clock.advance(SignedDuration::from_hours(25));

    let (status, _) = post_authed(
        &app,
        &format!("/v1/excursions/{}/rotate-code", host.excursion_id),
        &host.session_token,
    )
    .await;
    assert_eq!(status, StatusCode::NOT_FOUND);

    let ended = next_json_frame(&mut host_ws).await;
    assert_eq!(ended["type"], "excursion_ended");
    assert_eq!(ended["excursion_id"], host.excursion_id.to_string());
}

#[tokio::test]
async fn http_control_on_expired_excursion_broadcasts_excursion_ended_before_reaper_runs() {
    let clock = FakeClock::new("2026-12-20T12:00:00Z".parse().unwrap());
    let store = ExcursionStore::with_clock(Arc::new(clock.clone()));
    let app = build_router(store.clone());
    let host = store.create_excursion("Alex").unwrap();
    let addr = spawn_server(store).await;

    let mut host_ws = connect_ws(addr, &host.excursion_id.to_string(), &host.session_token).await;
    let _ = next_json_frame(&mut host_ws).await;

    // Advance past 24h TTL without invoking reap_expired()
    clock.advance(SignedDuration::from_hours(25));

    let (status, _) = post_authed(
        &app,
        &format!("/v1/excursions/{}/rotate-code", host.excursion_id),
        &host.session_token,
    )
    .await;
    assert_eq!(status, StatusCode::NOT_FOUND);

    let ended = next_json_frame(&mut host_ws).await;
    assert_eq!(ended["type"], "excursion_ended");
    assert_eq!(ended["excursion_id"], host.excursion_id.to_string());
}
