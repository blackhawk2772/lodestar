use std::sync::Arc;

use axum::body::Body;
use axum::http::{Request, StatusCode};
use chrono::{DateTime, Utc};
use http_body_util::BodyExt;
use lodestar_backend::{build_router, Clock, ExcursionStore};
use serde_json::Value;
use tower::ServiceExt;

const CROCKFORD_ALPHABET: &str = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";

struct FixedClock(DateTime<Utc>);

impl Clock for FixedClock {
    fn now(&self) -> DateTime<Utc> {
        self.0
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

async fn post_create(app: axum::Router, raw_body: String) -> axum::response::Response {
    app.oneshot(
        Request::builder()
            .method("POST")
            .uri("/v1/excursions")
            .header("content-type", "application/json")
            .body(Body::from(raw_body))
            .unwrap(),
    )
    .await
    .unwrap()
}

#[tokio::test]
async fn healthz_returns_200_ok() {
    let app = build_router(ExcursionStore::new());

    let response = app
        .oneshot(
            Request::builder()
                .uri("/healthz")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();

    assert_eq!(response.status(), StatusCode::OK);
    let body = read_json(response).await;
    assert_eq!(body["status"], "ok");
}

#[tokio::test]
async fn create_excursion_returns_crockford_join_code_token_and_exact_24h_expiry() {
    let fixed_now = DateTime::parse_from_rfc3339("2026-12-19T20:00:00Z")
        .unwrap()
        .to_utc();
    let app = build_router(ExcursionStore::with_clock(Arc::new(FixedClock(fixed_now))));

    let response = post_create(app, r#"{"display_name":"  Alex  "}"#.to_string()).await;

    assert_eq!(response.status(), StatusCode::CREATED);
    let body = read_json(response).await;

    let excursion_id = body["excursion_id"].as_str().expect("excursion_id string");
    let participant_id = body["participant_id"]
        .as_str()
        .expect("participant_id string");
    assert!(uuid::Uuid::parse_str(excursion_id).is_ok());
    assert!(uuid::Uuid::parse_str(participant_id).is_ok());

    let join_code = body["join_code"].as_str().expect("join_code string");
    assert_eq!(join_code.len(), 6);
    assert!(
        join_code.chars().all(|c| CROCKFORD_ALPHABET.contains(c)),
        "join_code {join_code} contained non-Crockford character"
    );

    let session_token = body["session_token"]
        .as_str()
        .expect("session_token string");
    assert_eq!(session_token.len(), 64);
    assert!(session_token.chars().all(|c| c.is_ascii_hexdigit()));

    assert_eq!(body["expires_at"], "2026-12-20T20:00:00Z");
}

#[tokio::test]
async fn create_excursion_accepts_32_char_and_32_emoji_boundaries() {
    let app = build_router(ExcursionStore::new());

    for valid in ["a".repeat(32), "🚴".repeat(32)] {
        let payload = serde_json::json!({ "display_name": valid }).to_string();
        let response = post_create(app.clone(), payload).await;
        assert_eq!(response.status(), StatusCode::CREATED);
    }
}

#[tokio::test]
async fn create_excursion_rejects_blank_or_overlong_display_name() {
    let app = build_router(ExcursionStore::new());

    for invalid in ["", "   ", &"a".repeat(33), &"🚴".repeat(33)] {
        let payload = serde_json::json!({ "display_name": invalid }).to_string();
        let response = post_create(app.clone(), payload).await;

        assert_eq!(
            response.status(),
            StatusCode::BAD_REQUEST,
            "expected 400 for display_name={invalid:?}"
        );
    }
}

#[tokio::test]
async fn create_excursion_rejects_malformed_or_missing_json_fields() {
    let app = build_router(ExcursionStore::new());

    let malformed = post_create(app.clone(), "{not-json".to_string()).await;
    assert_eq!(malformed.status(), StatusCode::BAD_REQUEST);

    let missing_field = post_create(app, "{}".to_string()).await;
    assert_eq!(missing_field.status(), StatusCode::UNPROCESSABLE_ENTITY);
}

#[tokio::test]
async fn create_excursion_generates_distinct_codes_and_tokens() {
    let app = build_router(ExcursionStore::new());

    let mut codes = std::collections::HashSet::new();
    let mut tokens = std::collections::HashSet::new();

    for _ in 0..20 {
        let response = post_create(app.clone(), r#"{"display_name":"Rider"}"#.to_string()).await;

        assert_eq!(response.status(), StatusCode::CREATED);
        let body = read_json(response).await;
        assert!(codes.insert(body["join_code"].as_str().unwrap().to_string()));
        assert!(tokens.insert(body["session_token"].as_str().unwrap().to_string()));
    }
}

#[test]
fn created_excursion_debug_redacts_session_token() {
    let store = ExcursionStore::new();
    let created = store.create_excursion("Alex").unwrap();
    let debug = format!("{created:?}");
    assert!(debug.contains("[REDACTED]"));
    assert!(!debug.contains(&created.session_token));
}
