use axum::body::Body;
use axum::http::{Request, StatusCode};
use http_body_util::BodyExt;
use lodestar_backend::{build_router, ExcursionStore};
use serde_json::Value;
use tower::ServiceExt;

const CROCKFORD_ALPHABET: &str = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";

async fn read_json(response: axum::response::Response) -> Value {
    let bytes = response
        .into_body()
        .collect()
        .await
        .expect("response body")
        .to_bytes();
    serde_json::from_slice(&bytes).expect("valid json body")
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
async fn create_excursion_returns_crockford_join_code_and_256bit_session_token() {
    let app = build_router(ExcursionStore::new());

    let response = app
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/v1/excursions")
                .header("content-type", "application/json")
                .body(Body::from(r#"{"display_name":"Alex"}"#))
                .unwrap(),
        )
        .await
        .unwrap();

    assert_eq!(response.status(), StatusCode::CREATED);
    let body = read_json(response).await;

    // Valid UUIDs for excursion_id and participant_id
    let excursion_id = body["excursion_id"].as_str().expect("excursion_id string");
    let participant_id = body["participant_id"]
        .as_str()
        .expect("participant_id string");
    assert!(uuid::Uuid::parse_str(excursion_id).is_ok());
    assert!(uuid::Uuid::parse_str(participant_id).is_ok());

    // 6-character Crockford Base32 join code (no I, L, O, U)
    let join_code = body["join_code"].as_str().expect("join_code string");
    assert_eq!(join_code.len(), 6);
    assert!(
        join_code.chars().all(|c| CROCKFORD_ALPHABET.contains(c)),
        "join_code {join_code} contained non-Crockford character"
    );

    // 256-bit (64 hex chars) opaque session_token
    let session_token = body["session_token"]
        .as_str()
        .expect("session_token string");
    assert_eq!(session_token.len(), 64);
    assert!(session_token.chars().all(|c| c.is_ascii_hexdigit()));

    // 24-hour RFC3339 expires_at
    let expires_at = body["expires_at"].as_str().expect("expires_at string");
    let parsed = chrono::DateTime::parse_from_rfc3339(expires_at).expect("valid RFC3339");
    let now = chrono::Utc::now();
    let delta_hours = (parsed.to_utc() - now).num_hours();
    assert!((23..=24).contains(&delta_hours));
}

#[tokio::test]
async fn create_excursion_rejects_blank_or_overlong_display_name() {
    let app = build_router(ExcursionStore::new());

    for invalid in ["", "   ", &"a".repeat(33)] {
        let payload = serde_json::json!({ "display_name": invalid }).to_string();
        let response = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/excursions")
                    .header("content-type", "application/json")
                    .body(Body::from(payload))
                    .unwrap(),
            )
            .await
            .unwrap();

        assert_eq!(
            response.status(),
            StatusCode::BAD_REQUEST,
            "expected 400 for display_name={invalid:?}"
        );
    }
}

#[tokio::test]
async fn create_excursion_generates_distinct_codes_and_tokens() {
    let app = build_router(ExcursionStore::new());

    let mut codes = std::collections::HashSet::new();
    let mut tokens = std::collections::HashSet::new();

    for _ in 0..20 {
        let response = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/excursions")
                    .header("content-type", "application/json")
                    .body(Body::from(r#"{"display_name":"Rider"}"#))
                    .unwrap(),
            )
            .await
            .unwrap();

        assert_eq!(response.status(), StatusCode::CREATED);
        let body = read_json(response).await;
        assert!(codes.insert(body["join_code"].as_str().unwrap().to_string()));
        assert!(tokens.insert(body["session_token"].as_str().unwrap().to_string()));
    }
}
