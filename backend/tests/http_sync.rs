mod common;

use axum::body::Body;
use axum::http::{header, Request, StatusCode};
use common::FakeClock;
use http_body_util::BodyExt;
use jiff::{SignedDuration, Timestamp};
use lodestar_backend::{build_router, ExcursionStore, PositionInput, SyncInput};
use serde_json::{json, Value};
use tower::ServiceExt;

async fn post_json(
    app: &axum::Router,
    path: &str,
    bearer: Option<&str>,
    body: Value,
) -> (StatusCode, Value) {
    let mut builder = Request::builder()
        .method("POST")
        .uri(path)
        .header(header::CONTENT_TYPE, "application/json");
    if let Some(token) = bearer {
        builder = builder.header(header::AUTHORIZATION, format!("Bearer {token}"));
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
async fn sync_uploads_position_returns_targets_and_short_circuits_when_unchanged() {
    let start: Timestamp = "2026-12-21T12:00:00Z".parse().unwrap();
    let clock = FakeClock::new(start);
    let store = ExcursionStore::with_clock(std::sync::Arc::new(clock.clone()));
    let app = build_router(store);

    let (status, host) = post_json(
        &app,
        "/v1/excursions",
        None,
        json!({ "display_name": "Alex" }),
    )
    .await;
    assert_eq!(status, StatusCode::CREATED);
    let exc_id = host["excursion_id"].as_str().unwrap();
    let join_code = host["join_code"].as_str().unwrap();
    let host_token = host["session_token"].as_str().unwrap();
    let host_id = host["participant_id"].as_str().unwrap();

    let (status, peer) = post_json(
        &app,
        "/v1/excursions/join",
        None,
        json!({ "join_code": join_code, "display_name": "Sam" }),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let peer_token = peer["session_token"].as_str().unwrap();
    let peer_id = peer["participant_id"].as_str().unwrap();

    let sync_path = format!("/v1/excursions/{exc_id}/sync");

    // Host uploads a position
    let (status, host_sync) = post_json(
        &app,
        &sync_path,
        Some(host_token),
        json!({
            "v": 1,
            "position": {
                "lat": 37.7749,
                "lng": -122.4194,
                "alt_m": 45.0,
                "heading_deg": 90.0,
                "accuracy_m": 4.0,
                "recorded_at": "2026-12-21T12:00:00Z"
            }
        }),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(host_sync["v"], 1);
    assert_eq!(host_sync["unchanged"], false);
    assert_eq!(host_sync["excursion_id"], exc_id);
    assert_eq!(host_sync["self_participant_id"], host_id);
    assert_eq!(host_sync["host_participant_id"], host_id);
    assert_eq!(host_sync["join_code"], join_code);
    assert_eq!(host_sync["participants"].as_array().unwrap().len(), 2);
    assert_eq!(host_sync["positions"].as_array().unwrap().len(), 1);
    let rev1 = host_sync["revision"].as_u64().unwrap();
    assert!(rev1 >= 2);

    // Peer syncs with no position: sees host's position, does NOT receive join_code
    let (status, peer_sync) =
        post_json(&app, &sync_path, Some(peer_token), json!({ "v": 1 })).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(peer_sync["unchanged"], false);
    assert_eq!(peer_sync["self_participant_id"], peer_id);
    assert_eq!(peer_sync["host_participant_id"], host_id);
    assert!(peer_sync.get("join_code").is_none() || peer_sync["join_code"].is_null());
    assert_eq!(peer_sync["positions"].as_array().unwrap().len(), 1);
    assert_eq!(peer_sync["positions"][0]["target_id"], host_id);
    assert_eq!(peer_sync["positions"][0]["lat"], 37.7749);
    assert_eq!(peer_sync["positions"][0]["lng"], -122.4194);
    assert_eq!(peer_sync["revision"].as_u64().unwrap(), rev1);

    // Peer polls again with matching since_revision and no mutation -> unchanged short-circuit
    let (status, unchanged) = post_json(
        &app,
        &sync_path,
        Some(peer_token),
        json!({ "v": 1, "since_revision": rev1 }),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(unchanged["unchanged"], true);
    assert_eq!(unchanged["revision"], rev1);
    assert!(unchanged["expires_at"].as_str().is_some());
    assert!(unchanged.get("participants").is_none());
    assert!(unchanged.get("positions").is_none());
}

#[tokio::test]
async fn sync_rejects_missing_or_invalid_bearer_and_unknown_or_expired_excursion() {
    let start: Timestamp = "2026-12-21T12:00:00Z".parse().unwrap();
    let clock = FakeClock::new(start);
    let store = ExcursionStore::with_clock(std::sync::Arc::new(clock.clone()));
    let app = build_router(store);

    let (status, host) = post_json(
        &app,
        "/v1/excursions",
        None,
        json!({ "display_name": "Alex" }),
    )
    .await;
    assert_eq!(status, StatusCode::CREATED);
    let exc_id = host["excursion_id"].as_str().unwrap();
    let host_token = host["session_token"].as_str().unwrap();
    let sync_path = format!("/v1/excursions/{exc_id}/sync");

    let (status, _) = post_json(&app, &sync_path, None, json!({ "v": 1 })).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);

    let (status, _) = post_json(&app, &sync_path, Some("wrong-token"), json!({ "v": 1 })).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);

    let (status, _) = post_json(
        &app,
        "/v1/excursions/00000000-0000-4000-8000-000000000000/sync",
        Some(host_token),
        json!({ "v": 1 }),
    )
    .await;
    assert_eq!(status, StatusCode::NOT_FOUND);

    // Expire excursion after 24h
    clock.advance(SignedDuration::from_hours(24));
    let (status, _) = post_json(&app, &sync_path, Some(host_token), json!({ "v": 1 })).await;
    assert_eq!(status, StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn sync_rejects_out_of_bounds_position_and_unsupported_version() {
    let app = build_router(ExcursionStore::new());
    let (_, host) = post_json(
        &app,
        "/v1/excursions",
        None,
        json!({ "display_name": "Alex" }),
    )
    .await;
    let exc_id = host["excursion_id"].as_str().unwrap();
    let host_token = host["session_token"].as_str().unwrap();
    let sync_path = format!("/v1/excursions/{exc_id}/sync");

    let (status, _) = post_json(&app, &sync_path, Some(host_token), json!({ "v": 2 })).await;
    assert_eq!(status, StatusCode::BAD_REQUEST);

    let (status, _) = post_json(
        &app,
        &sync_path,
        Some(host_token),
        json!({
            "v": 1,
            "position": {
                "lat": 91.0,
                "lng": 0.0,
                "recorded_at": "2026-12-21T12:00:00Z"
            }
        }),
    )
    .await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
}

#[tokio::test]
async fn sync_computes_connected_from_last_seen_at_and_evicts_after_grace_window() {
    let start: Timestamp = "2026-12-21T12:00:00Z".parse().unwrap();
    let clock = FakeClock::new(start);
    let store = ExcursionStore::with_clock(std::sync::Arc::new(clock.clone()));
    let app = build_router(store);

    let (_, host) = post_json(
        &app,
        "/v1/excursions",
        None,
        json!({ "display_name": "Alex" }),
    )
    .await;
    let exc_id = host["excursion_id"].as_str().unwrap();
    let join_code = host["join_code"].as_str().unwrap();
    let host_token = host["session_token"].as_str().unwrap();

    let (_, peer) = post_json(
        &app,
        "/v1/excursions/join",
        None,
        json!({ "join_code": join_code, "display_name": "Sam" }),
    )
    .await;
    let peer_token = peer["session_token"].as_str().unwrap();
    let peer_id = peer["participant_id"].as_str().unwrap();
    let sync_path = format!("/v1/excursions/{exc_id}/sync");

    // Both sync at t=0 -> both connected
    let (_, resp) = post_json(&app, &sync_path, Some(peer_token), json!({ "v": 1 })).await;
    assert!(resp["participants"]
        .as_array()
        .unwrap()
        .iter()
        .all(|p| p["connected"] == true));

    // Advance 91s: peer did not sync, host syncs -> peer connected == false
    clock.advance(SignedDuration::from_secs(91));
    let (status, resp) = post_json(&app, &sync_path, Some(host_token), json!({ "v": 1 })).await;
    assert_eq!(status, StatusCode::OK);
    let peer_view = resp["participants"]
        .as_array()
        .unwrap()
        .iter()
        .find(|p| p["participant_id"] == peer_id)
        .unwrap();
    assert_eq!(peer_view["connected"], false);

    // Advance to 45m+ from t=0: host keeps syncing, peer is evicted after grace window
    clock.advance(SignedDuration::from_secs(44 * 60));
    let (status, resp) = post_json(&app, &sync_path, Some(host_token), json!({ "v": 1 })).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(resp["participants"].as_array().unwrap().len(), 1);
}

#[tokio::test]
async fn sync_enforces_per_session_rate_limit() {
    let start: Timestamp = "2026-12-21T12:00:00Z".parse().unwrap();
    let clock = FakeClock::new(start);
    let store = ExcursionStore::with_clock(std::sync::Arc::new(clock.clone()));
    let app = build_router(store);

    let (_, host) = post_json(
        &app,
        "/v1/excursions",
        None,
        json!({ "display_name": "Alex" }),
    )
    .await;
    let exc_id = host["excursion_id"].as_str().unwrap();
    let host_token = host["session_token"].as_str().unwrap();
    let sync_path = format!("/v1/excursions/{exc_id}/sync");

    for _ in 0..10 {
        let (status, _) = post_json(&app, &sync_path, Some(host_token), json!({ "v": 1 })).await;
        assert_eq!(status, StatusCode::OK);
    }

    let (status, _) = post_json(&app, &sync_path, Some(host_token), json!({ "v": 1 })).await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS);

    // After 10s window expires, sync succeeds again
    clock.advance(SignedDuration::from_secs(11));
    let (status, _) = post_json(&app, &sync_path, Some(host_token), json!({ "v": 1 })).await;
    assert_eq!(status, StatusCode::OK);
}

#[test]
fn sync_debug_redacts_coordinates() {
    let input = SyncInput {
        v: 1,
        position: Some(PositionInput {
            lat: 37.123456,
            lng: -122.987654,
            alt_m: Some(321.0),
            heading_deg: Some(180.0),
            accuracy_m: Some(3.0),
            recorded_at: "2026-12-21T12:00:00Z".parse().unwrap(),
        }),
        is_paused: None,
        since_revision: None,
    };
    let debug = format!("{input:?}");
    assert!(!debug.contains("37.123456"));
    assert!(!debug.contains("-122.987654"));
    assert!(!debug.contains("321"));
}

#[tokio::test]
async fn sync_reciprocal_pause_hides_positions_ignores_upload_and_never_unchanged_on_transition() {
    let start: Timestamp = "2026-12-21T12:00:00Z".parse().unwrap();
    let clock = FakeClock::new(start);
    let store = ExcursionStore::with_clock(std::sync::Arc::new(clock.clone()));
    let app = build_router(store);

    let (_, host) = post_json(
        &app,
        "/v1/excursions",
        None,
        json!({ "display_name": "Alex" }),
    )
    .await;
    let exc_id = host["excursion_id"].as_str().unwrap();
    let join_code = host["join_code"].as_str().unwrap();
    let host_token = host["session_token"].as_str().unwrap();
    let host_id = host["participant_id"].as_str().unwrap();

    let (_, peer) = post_json(
        &app,
        "/v1/excursions/join",
        None,
        json!({ "join_code": join_code, "display_name": "Sam" }),
    )
    .await;
    let peer_token = peer["session_token"].as_str().unwrap();
    let peer_id = peer["participant_id"].as_str().unwrap();
    let sync_path = format!("/v1/excursions/{exc_id}/sync");

    // Host publishes a position
    let (_, h1) = post_json(
        &app,
        &sync_path,
        Some(host_token),
        json!({
            "v": 1,
            "position": { "lat": 37.77, "lng": -122.42, "recorded_at": "2026-12-21T12:00:00Z" }
        }),
    )
    .await;
    let rev = h1["revision"].as_u64().unwrap();

    // Peer syncs while active -> sees host position
    let (_, p1) = post_json(&app, &sync_path, Some(peer_token), json!({ "v": 1 })).await;
    assert_eq!(p1["positions"].as_array().unwrap().len(), 1);

    // Peer pauses WITH a position upload AND matching since_revision:
    // MUST NOT return unchanged: true, MUST return empty positions, MUST NOT store uploaded position
    let (status, p2) = post_json(
        &app,
        &sync_path,
        Some(peer_token),
        json!({
            "v": 1,
            "is_paused": true,
            "since_revision": rev,
            "position": { "lat": 38.0, "lng": -123.0, "recorded_at": "2026-12-21T12:00:05Z" }
        }),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(p2["unchanged"], false);
    assert_eq!(p2["positions"].as_array().unwrap().len(), 0);
    let paused_rev = p2["revision"].as_u64().unwrap();
    assert!(paused_rev > rev);

    // Host sees peer marked is_paused: true and NO peer position stored
    let (_, h2) = post_json(&app, &sync_path, Some(host_token), json!({ "v": 1 })).await;
    let peer_view = h2["participants"]
        .as_array()
        .unwrap()
        .iter()
        .find(|p| p["participant_id"] == peer_id)
        .unwrap();
    assert_eq!(peer_view["is_paused"], true);
    assert!(h2["positions"]
        .as_array()
        .unwrap()
        .iter()
        .all(|pos| pos["target_id"] == host_id));

    // Peer resumes with matching since_revision -> MUST NOT return unchanged, MUST restore host position
    let (status, p3) = post_json(
        &app,
        &sync_path,
        Some(peer_token),
        json!({ "v": 1, "is_paused": false, "since_revision": paused_rev }),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(p3["unchanged"], false);
    assert_eq!(p3["positions"].as_array().unwrap().len(), 1);
    assert_eq!(p3["positions"][0]["target_id"], host_id);
}

#[tokio::test]
async fn sync_reflects_host_rotation_extension_promotion_and_end_returns_404() {
    let start: Timestamp = "2026-12-21T12:00:00Z".parse().unwrap();
    let clock = FakeClock::new(start);
    let store = ExcursionStore::with_clock(std::sync::Arc::new(clock.clone()));
    let app = build_router(store);

    let (_, host) = post_json(
        &app,
        "/v1/excursions",
        None,
        json!({ "display_name": "Alex" }),
    )
    .await;
    let exc_id = host["excursion_id"].as_str().unwrap();
    let join_code = host["join_code"].as_str().unwrap();
    let host_token = host["session_token"].as_str().unwrap();

    clock.advance(SignedDuration::from_secs(1));
    let (_, peer) = post_json(
        &app,
        "/v1/excursions/join",
        None,
        json!({ "join_code": join_code, "display_name": "Sam" }),
    )
    .await;
    let peer_token = peer["session_token"].as_str().unwrap();
    let peer_id = peer["participant_id"].as_str().unwrap();
    let sync_path = format!("/v1/excursions/{exc_id}/sync");

    // Rotate code and extend excursion
    let (status, rotated) = post_json(
        &app,
        &format!("/v1/excursions/{exc_id}/rotate-code"),
        Some(host_token),
        json!({}),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let new_code = rotated["join_code"].as_str().unwrap();

    let (status, extended) = post_json(
        &app,
        &format!("/v1/excursions/{exc_id}/extend"),
        Some(host_token),
        json!({}),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let new_expiry = extended["expires_at"].as_str().unwrap();

    // Host sees rotated code and new expiry on next sync
    let (_, h_sync) = post_json(&app, &sync_path, Some(host_token), json!({ "v": 1 })).await;
    assert_eq!(h_sync["join_code"], new_code);
    assert_eq!(h_sync["expires_at"], new_expiry);

    // Host leaves -> peer is auto-promoted to host and receives join_code on next sync
    let (status, _) = post_json(
        &app,
        &format!("/v1/excursions/{exc_id}/leave"),
        Some(host_token),
        json!({}),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    let (_, p_sync) = post_json(&app, &sync_path, Some(peer_token), json!({ "v": 1 })).await;
    assert_eq!(p_sync["host_participant_id"], peer_id);
    assert_eq!(p_sync["join_code"], new_code);
    assert_eq!(p_sync["participants"].as_array().unwrap().len(), 1);
    assert_eq!(p_sync["participants"][0]["is_host"], true);

    // New host ends excursion -> next sync returns 404
    let (status, _) = post_json(
        &app,
        &format!("/v1/excursions/{exc_id}/end"),
        Some(peer_token),
        json!({}),
    )
    .await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    let (status, _) = post_json(&app, &sync_path, Some(peer_token), json!({ "v": 1 })).await;
    assert_eq!(status, StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn sync_connected_transition_breaks_unchanged_in_both_directions() {
    let start: Timestamp = "2026-12-21T12:00:00Z".parse().unwrap();
    let clock = FakeClock::new(start);
    let store = ExcursionStore::with_clock(std::sync::Arc::new(clock.clone()));
    let app = build_router(store);

    let (_, host) = post_json(
        &app,
        "/v1/excursions",
        None,
        json!({ "display_name": "Alex" }),
    )
    .await;
    let exc_id = host["excursion_id"].as_str().unwrap();
    let join_code = host["join_code"].as_str().unwrap();
    let host_token = host["session_token"].as_str().unwrap();

    let (_, peer) = post_json(
        &app,
        "/v1/excursions/join",
        None,
        json!({ "join_code": join_code, "display_name": "Sam" }),
    )
    .await;
    let peer_token = peer["session_token"].as_str().unwrap();
    let peer_id = peer["participant_id"].as_str().unwrap();
    let sync_path = format!("/v1/excursions/{exc_id}/sync");

    let (_, h1) = post_json(&app, &sync_path, Some(host_token), json!({ "v": 1 })).await;
    let rev1 = h1["revision"].as_u64().unwrap();

    // Advance 91s: peer went offline; host polls WITH since_revision -> MUST NOT return unchanged!
    clock.advance(SignedDuration::from_secs(91));
    let (status, h2) = post_json(
        &app,
        &sync_path,
        Some(host_token),
        json!({ "v": 1, "since_revision": rev1 }),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(h2["unchanged"], false);
    let rev2 = h2["revision"].as_u64().unwrap();
    assert!(rev2 > rev1);
    let peer_view = h2["participants"]
        .as_array()
        .unwrap()
        .iter()
        .find(|p| p["participant_id"] == peer_id)
        .unwrap();
    assert_eq!(peer_view["connected"], false);

    // Peer sends a stationary heartbeat (no position) -> comes back online, breaks unchanged for host!
    let (status, _) = post_json(&app, &sync_path, Some(peer_token), json!({ "v": 1 })).await;
    assert_eq!(status, StatusCode::OK);

    let (status, h3) = post_json(
        &app,
        &sync_path,
        Some(host_token),
        json!({ "v": 1, "since_revision": rev2 }),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(h3["unchanged"], false);
    let peer_view_back = h3["participants"]
        .as_array()
        .unwrap()
        .iter()
        .find(|p| p["participant_id"] == peer_id)
        .unwrap();
    assert_eq!(peer_view_back["connected"], true);
}

#[tokio::test]
async fn sync_invalid_position_does_not_mutate_presence_or_revision() {
    let start: Timestamp = "2026-12-21T12:00:00Z".parse().unwrap();
    let clock = FakeClock::new(start);
    let store = ExcursionStore::with_clock(std::sync::Arc::new(clock.clone()));
    let app = build_router(store);

    let (_, host) = post_json(
        &app,
        "/v1/excursions",
        None,
        json!({ "display_name": "Alex" }),
    )
    .await;
    let exc_id = host["excursion_id"].as_str().unwrap();
    let join_code = host["join_code"].as_str().unwrap();
    let host_token = host["session_token"].as_str().unwrap();
    let host_id = host["participant_id"].as_str().unwrap();

    let (_, peer) = post_json(
        &app,
        "/v1/excursions/join",
        None,
        json!({ "join_code": join_code, "display_name": "Sam" }),
    )
    .await;
    let peer_token = peer["session_token"].as_str().unwrap();
    let sync_path = format!("/v1/excursions/{exc_id}/sync");

    // Advance past 90s online window, then host sends invalid lat -> 400 must NOT refresh host presence
    clock.advance(SignedDuration::from_secs(91));
    let (status, _) = post_json(
        &app,
        &sync_path,
        Some(host_token),
        json!({
            "v": 1,
            "position": { "lat": 91.0, "lng": 0.0, "recorded_at": "2026-12-21T12:01:31Z" }
        }),
    )
    .await;
    assert_eq!(status, StatusCode::BAD_REQUEST);

    let (_, peer_view) = post_json(&app, &sync_path, Some(peer_token), json!({ "v": 1 })).await;
    let host_state = peer_view["participants"]
        .as_array()
        .unwrap()
        .iter()
        .find(|p| p["participant_id"] == host_id)
        .unwrap();
    assert_eq!(host_state["connected"], false);
}

#[tokio::test]
async fn sync_unsupported_version_and_rate_limit_return_accurate_error_messages() {
    let start: Timestamp = "2026-12-21T12:00:00Z".parse().unwrap();
    let clock = FakeClock::new(start);
    let store = ExcursionStore::with_clock(std::sync::Arc::new(clock));
    let app = build_router(store);

    let (_, host) = post_json(
        &app,
        "/v1/excursions",
        None,
        json!({ "display_name": "Alex" }),
    )
    .await;
    let exc_id = host["excursion_id"].as_str().unwrap();
    let host_token = host["session_token"].as_str().unwrap();
    let sync_path = format!("/v1/excursions/{exc_id}/sync");

    let (status, err_v) = post_json(&app, &sync_path, Some(host_token), json!({ "v": 2 })).await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    let msg_v = err_v["error"].as_str().unwrap();
    assert!(msg_v.contains("version"), "got: {msg_v}");

    for _ in 0..10 {
        let (status, _) = post_json(&app, &sync_path, Some(host_token), json!({ "v": 1 })).await;
        assert_eq!(status, StatusCode::OK);
    }
    let (status, err_rl) = post_json(&app, &sync_path, Some(host_token), json!({ "v": 1 })).await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS);
    let msg_rl = err_rl["error"].as_str().unwrap();
    assert!(
        !msg_rl.contains("join"),
        "got misleading join msg: {msg_rl}"
    );
}

#[tokio::test]
async fn sync_resume_omits_expired_positions_and_ttl_expiry_breaks_unchanged() {
    let start: Timestamp = "2026-12-21T12:00:00Z".parse().unwrap();
    let clock = FakeClock::new(start);
    let store = ExcursionStore::with_clock(std::sync::Arc::new(clock.clone()));
    let app = build_router(store);

    let (_, host) = post_json(
        &app,
        "/v1/excursions",
        None,
        json!({ "display_name": "Alex" }),
    )
    .await;
    let exc_id = host["excursion_id"].as_str().unwrap();
    let join_code = host["join_code"].as_str().unwrap();
    let host_token = host["session_token"].as_str().unwrap();
    let sync_path = format!("/v1/excursions/{exc_id}/sync");

    let (_, peer) = post_json(
        &app,
        "/v1/excursions/join",
        None,
        json!({ "join_code": join_code, "display_name": "Sam" }),
    )
    .await;
    let peer_token = peer["session_token"].as_str().unwrap();

    // Host publishes a position at t=0, peer pauses at t=0.
    let (_, h1) = post_json(
        &app,
        &sync_path,
        Some(host_token),
        json!({
            "v": 1,
            "position": { "lat": 37.77, "lng": -122.42, "recorded_at": "2026-12-21T12:00:00Z" }
        }),
    )
    .await;
    assert_eq!(h1["positions"].as_array().unwrap().len(), 1);
    let rev = h1["revision"].as_u64().unwrap();

    let (_, _) = post_json(
        &app,
        &sync_path,
        Some(peer_token),
        json!({ "v": 1, "is_paused": true }),
    )
    .await;

    // Keep both within 45m grace while advancing past 60m position TTL.
    clock.advance(SignedDuration::from_secs(30 * 60));
    post_json(&app, &sync_path, Some(host_token), json!({ "v": 1 })).await;
    post_json(&app, &sync_path, Some(peer_token), json!({ "v": 1 })).await;

    clock.advance(SignedDuration::from_secs(31 * 60));
    let (_, h2) = post_json(
        &app,
        &sync_path,
        Some(host_token),
        json!({ "v": 1, "since_revision": rev }),
    )
    .await;
    assert_eq!(h2["unchanged"], false);
    assert_eq!(h2["positions"].as_array().unwrap().len(), 0);

    let (_, p_resumed) = post_json(
        &app,
        &sync_path,
        Some(peer_token),
        json!({ "v": 1, "is_paused": false }),
    )
    .await;
    assert_eq!(p_resumed["positions"].as_array().unwrap().len(), 0);
}

#[tokio::test]
async fn structured_logs_never_contain_coordinates_or_session_tokens() {
    use std::io;
    use std::sync::{Arc, Mutex};

    #[derive(Clone, Default)]
    struct SharedBuf(Arc<Mutex<Vec<u8>>>);
    struct Guard(Arc<Mutex<Vec<u8>>>);
    impl io::Write for Guard {
        fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
            self.0.lock().unwrap().extend_from_slice(buf);
            Ok(buf.len())
        }
        fn flush(&mut self) -> io::Result<()> {
            Ok(())
        }
    }
    impl<'a> tracing_subscriber::fmt::MakeWriter<'a> for SharedBuf {
        type Writer = Guard;
        fn make_writer(&'a self) -> Self::Writer {
            Guard(self.0.clone())
        }
    }

    let buf = SharedBuf::default();
    let subscriber = tracing_subscriber::fmt()
        .json()
        .with_writer(buf.clone())
        .finish();
    let _guard = tracing::subscriber::set_default(subscriber);

    let app = build_router(ExcursionStore::new());
    let (_, host) = post_json(
        &app,
        "/v1/excursions",
        None,
        json!({ "display_name": "Alex" }),
    )
    .await;
    let exc_id = host["excursion_id"].as_str().unwrap();
    let token = host["session_token"].as_str().unwrap();
    let _ = post_json(
        &app,
        &format!("/v1/excursions/{exc_id}/sync"),
        Some(token),
        json!({
            "v": 1,
            "position": { "lat": 48.137154, "lng": 11.576124, "recorded_at": "2026-12-21T12:00:00Z" }
        }),
    )
    .await;

    let logged = String::from_utf8(buf.0.lock().unwrap().clone()).unwrap();
    assert!(!logged.contains("48.137154"));
    assert!(!logged.contains("11.576124"));
    assert!(!logged.contains(token));
}
