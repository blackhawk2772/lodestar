use std::fmt;

use axum::extract::State;
use axum::http::StatusCode;
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Json, Router};
use chrono::{DateTime, Utc};
use serde::{Deserialize, Serialize};
use tracing::info;
use uuid::Uuid;

use crate::domain::{DomainError, ExcursionStore};

#[derive(Debug, Serialize)]
struct HealthResponse {
    status: &'static str,
}

#[derive(Debug, Deserialize)]
struct CreateExcursionRequest {
    display_name: String,
}

#[derive(Serialize)]
struct CreateExcursionResponse {
    excursion_id: Uuid,
    join_code: String,
    participant_id: Uuid,
    session_token: String,
    expires_at: DateTime<Utc>,
}

impl fmt::Debug for CreateExcursionResponse {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("CreateExcursionResponse")
            .field("excursion_id", &self.excursion_id)
            .field("join_code", &self.join_code)
            .field("participant_id", &self.participant_id)
            .field("session_token", &"[REDACTED]")
            .field("expires_at", &self.expires_at)
            .finish()
    }
}

#[derive(Debug, Serialize)]
struct ErrorResponse {
    error: &'static str,
}

pub fn build_router(store: ExcursionStore) -> Router {
    Router::new()
        .route("/healthz", get(healthz))
        .route("/v1/excursions", post(create_excursion))
        .with_state(store)
}

async fn healthz() -> Json<HealthResponse> {
    Json(HealthResponse { status: "ok" })
}

async fn create_excursion(
    State(store): State<ExcursionStore>,
    Json(payload): Json<CreateExcursionRequest>,
) -> Response {
    match store.create_excursion(&payload.display_name) {
        Ok(created) => {
            info!(excursion_id = %created.excursion_id, "excursion created");
            (
                StatusCode::CREATED,
                Json(CreateExcursionResponse {
                    excursion_id: created.excursion_id,
                    join_code: created.join_code,
                    participant_id: created.participant_id,
                    session_token: created.session_token,
                    expires_at: created.expires_at,
                }),
            )
                .into_response()
        }
        Err(DomainError::InvalidDisplayName) => (
            StatusCode::BAD_REQUEST,
            Json(ErrorResponse {
                error: "display_name must be between 1 and 32 characters",
            }),
        )
            .into_response(),
    }
}
