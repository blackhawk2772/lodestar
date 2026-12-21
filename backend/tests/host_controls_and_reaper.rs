mod common;

use std::sync::Arc;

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
async fn non_host_gets_403_on_host_controls_and_extend_clamps_to_72h() {
    let start: Timestamp = "2026-12-21T12:00:00Z".parse().unwrap();
    let clock = FakeClock::new(start);
    let store = ExcursionStore::with_clock(Arc::new(clock));
    let app = build_router(store);

    let (_, host) = post_json(
        &app,
        "/v1/excursions",
        None,
        json!({ "display_name": "Host" }),
    )
    .await;
    let exc_id = host["excursion_id"].as_str().unwrap();
    let code = host["join_code"].as_str().unwrap();
    let host_token = host["session_token"].as_str().unwrap();

    let (_, peer) = post_json(
        &app,
        "/v1/excursions/join",
        None,
        json!({ "join_code": code, "display_name": "Peer" }),
    )
    .await;
    let peer_token = peer["session_token"].as_str().unwrap();

    for path in ["rotate-code", "extend", "end"] {
        let (status, _) = post_json(
            &app,
            &format!("/v1/excursions/{exc_id}/{path}"),
            Some(peer_token),
            json!({}),
        )
        .await;
        assert_eq!(status, StatusCode::FORBIDDEN);
    }

    // Extend multiple times clamps at now + 72h.
    let expected_cap = start.checked_add(SignedDuration::from_hours(72)).unwrap();
    for _ in 0..4 {
        let (status, resp) = post_json(
            &app,
            &format!("/v1/excursions/{exc_id}/extend"),
            Some(host_token),
            json!({}),
        )
        .await;
        assert_eq!(status, StatusCode::OK);
        let ts: Timestamp = resp["expires_at"].as_str().unwrap().parse().unwrap();
        assert!(ts <= expected_cap);
    }
}

#[test]
fn ttl_reaper_evicts_expired_positions_participants_and_excursions() {
    let start: Timestamp = "2026-12-21T12:00:00Z".parse().unwrap();
    let clock = FakeClock::new(start);
    let store = ExcursionStore::with_clock(Arc::new(clock.clone()));

    let created = store.create_excursion("Host").unwrap();
    let joined = store
        .join_excursion(&created.join_code, "Peer", store.rate_limit_key("1.2.3.4"))
        .unwrap();

    // Host uploads a position at t=0.
    store
        .sync_excursion(
            created.excursion_id,
            &created.session_token,
            SyncInput {
                v: 1,
                position: Some(PositionInput {
                    lat: 37.77,
                    lng: -122.42,
                    alt_m: None,
                    heading_deg: None,
                    accuracy_m: None,
                    recorded_at: start,
                }),
                is_paused: None,
                since_revision: None,
            },
        )
        .unwrap();

    // Keep host alive at 30m, let peer go stale past 45m.
    clock.advance(SignedDuration::from_secs(30 * 60));
    store
        .sync_excursion(
            created.excursion_id,
            &created.session_token,
            SyncInput {
                v: 1,
                position: None,
                is_paused: None,
                since_revision: None,
            },
        )
        .unwrap();

    clock.advance(SignedDuration::from_secs(16 * 60));
    let summary = store.reap_expired();
    assert_eq!(summary.expired_participants, 1);
    assert_eq!(summary.expired_excursions, 0);
    assert_eq!(joined.excursion_id, created.excursion_id);

    // Advance past 60m position TTL (host's position from t=0 expires).
    clock.advance(SignedDuration::from_secs(20 * 60));
    let summary2 = store.reap_expired();
    assert_eq!(summary2.expired_positions, 1);

    // Advance past 24h excursion TTL.
    clock.advance(SignedDuration::from_hours(24));
    let summary3 = store.reap_expired();
    assert_eq!(summary3.expired_excursions, 1);
    assert_eq!(store.excursion_counts().0, 0);
}
