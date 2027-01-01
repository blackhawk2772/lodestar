use std::fmt;
use std::net::SocketAddr;
use std::time::Instant;

use axum::extract::{ConnectInfo, Extension, MatchedPath, Path, Request, State};
use axum::http::{header, HeaderMap, StatusCode};
use axum::middleware::{self, Next};
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Json, Router};
use jiff::Timestamp;
use serde::{Deserialize, Serialize};
use tracing::info;
use uuid::Uuid;

use crate::domain::{DomainError, ExcursionStore, RateLimitKey, SyncInput};
use crate::metrics::{Metrics, PROMETHEUS_CONTENT_TYPE};
use crate::web;

#[derive(Debug, Clone, Default)]
pub struct HttpConfig {
    pub trust_proxy_headers: bool,
}

#[derive(Clone)]
struct AppState {
    store: ExcursionStore,
    config: HttpConfig,
    metrics: Metrics,
}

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
    expires_at: Timestamp,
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

#[derive(Debug, Deserialize)]
struct JoinExcursionRequest {
    join_code: String,
    display_name: String,
}

#[derive(Serialize)]
struct JoinExcursionResponse {
    excursion_id: Uuid,
    participant_id: Uuid,
    session_token: String,
    expires_at: Timestamp,
}

impl fmt::Debug for JoinExcursionResponse {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("JoinExcursionResponse")
            .field("excursion_id", &self.excursion_id)
            .field("participant_id", &self.participant_id)
            .field("session_token", &"[REDACTED]")
            .field("expires_at", &self.expires_at)
            .finish()
    }
}

#[derive(Debug, Serialize)]
struct RotateCodeResponse {
    join_code: String,
}

#[derive(Debug, Serialize)]
struct ExtendExcursionResponse {
    expires_at: Timestamp,
}

#[derive(Debug, Serialize)]
struct ErrorResponse {
    error: &'static str,
}

pub fn build_router(store: ExcursionStore) -> Router {
    build_router_with_config(store, HttpConfig::default())
}

pub fn build_router_with_config(store: ExcursionStore, config: HttpConfig) -> Router {
    build_routers_with_config(store, config).0
}

/// Builds the `(public_router, metrics_router)` pair sharing the same store and metrics state.
///
/// `/metrics` is intentionally omitted from `public_router` so it can be bound to an
/// internal-only port for Prometheus scraping (e.g. Fly.io `[metrics]`).
pub fn build_routers_with_config(store: ExcursionStore, config: HttpConfig) -> (Router, Router) {
    let state = AppState {
        store,
        config,
        metrics: Metrics::new(),
    };
    let public_router = Router::new()
        .route("/", get(web::index))
        .route("/join", get(web::index))
        .route("/join/{code}", get(web::index))
        .route("/web/styles.css", get(web::styles))
        .route("/web/core.js", get(web::core_js))
        .route("/web/app.js", get(web::app_js))
        .route("/web/icon.svg", get(web::icon_svg))
        .route("/manifest.webmanifest", get(web::manifest))
        .route("/healthz", get(healthz))
        .route("/v1/excursions", post(create_excursion))
        .route("/v1/excursions/join", post(join_excursion))
        .route("/v1/excursions/{id}/rotate-code", post(rotate_code))
        .route("/v1/excursions/{id}/extend", post(extend_excursion))
        .route("/v1/excursions/{id}/end", post(end_excursion))
        .route("/v1/excursions/{id}/leave", post(leave_excursion))
        .route("/v1/excursions/{id}/sync", post(sync_excursion))
        .layer(middleware::from_fn_with_state(
            state.clone(),
            observe_http_request,
        ))
        .with_state(state.clone());
    let metrics_router = Router::new()
        .route("/metrics", get(prometheus_metrics))
        .with_state(state);
    (public_router, metrics_router)
}

async fn observe_http_request(
    State(state): State<AppState>,
    request: Request,
    next: Next,
) -> Response {
    let route = request
        .extensions()
        .get::<MatchedPath>()
        .map(|path| path.as_str().to_string())
        .unwrap_or_else(|| "unmatched".to_string());
    let cf_country = request
        .headers()
        .get("cf-ipcountry")
        .and_then(|v| v.to_str().ok())
        .map(str::to_string);
    let started = Instant::now();
    let response = next.run(request).await;
    state.metrics.observe_http_request(
        &route,
        response.status().as_u16(),
        started.elapsed(),
        state.config.trust_proxy_headers,
        cf_country.as_deref(),
    );
    response
}

async fn healthz() -> Json<HealthResponse> {
    Json(HealthResponse { status: "ok" })
}

async fn prometheus_metrics(State(state): State<AppState>) -> Response {
    let body = state.metrics.render_prometheus(&state.store);
    (
        StatusCode::OK,
        [(header::CONTENT_TYPE, PROMETHEUS_CONTENT_TYPE)],
        body,
    )
        .into_response()
}

async fn create_excursion(
    State(state): State<AppState>,
    Json(payload): Json<CreateExcursionRequest>,
) -> Response {
    match state.store.create_excursion(&payload.display_name) {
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
        Err(err) => domain_error_response(&state.metrics, err),
    }
}

async fn join_excursion(
    State(state): State<AppState>,
    headers: HeaderMap,
    connect_info: Option<Extension<ConnectInfo<SocketAddr>>>,
    Json(payload): Json<JoinExcursionRequest>,
) -> Response {
    let client_key = extract_client_key(
        &state.store,
        &headers,
        connect_info.map(|Extension(ci)| ci),
        state.config.trust_proxy_headers,
    );
    match state
        .store
        .join_excursion(&payload.join_code, &payload.display_name, client_key)
    {
        Ok(joined) => {
            info!(
                excursion_id = %joined.excursion_id,
                participant_id = %joined.participant_id,
                "participant joined excursion"
            );
            (
                StatusCode::OK,
                Json(JoinExcursionResponse {
                    excursion_id: joined.excursion_id,
                    participant_id: joined.participant_id,
                    session_token: joined.session_token,
                    expires_at: joined.expires_at,
                }),
            )
                .into_response()
        }
        Err(err) => domain_error_response(&state.metrics, err),
    }
}

async fn rotate_code(
    State(state): State<AppState>,
    Path(excursion_id): Path<Uuid>,
    headers: HeaderMap,
) -> Response {
    let Some(token) = extract_bearer_token(&headers) else {
        return domain_error_response(&state.metrics, DomainError::Unauthorized);
    };
    match state.store.rotate_join_code(excursion_id, token) {
        Ok(join_code) => {
            info!(%excursion_id, "join code rotated");
            (StatusCode::OK, Json(RotateCodeResponse { join_code })).into_response()
        }
        Err(err) => domain_error_response(&state.metrics, err),
    }
}

async fn extend_excursion(
    State(state): State<AppState>,
    Path(excursion_id): Path<Uuid>,
    headers: HeaderMap,
) -> Response {
    let Some(token) = extract_bearer_token(&headers) else {
        return domain_error_response(&state.metrics, DomainError::Unauthorized);
    };
    match state.store.extend_excursion(excursion_id, token) {
        Ok(expires_at) => {
            info!(%excursion_id, "excursion extended");
            (StatusCode::OK, Json(ExtendExcursionResponse { expires_at })).into_response()
        }
        Err(err) => domain_error_response(&state.metrics, err),
    }
}

async fn end_excursion(
    State(state): State<AppState>,
    Path(excursion_id): Path<Uuid>,
    headers: HeaderMap,
) -> Response {
    let Some(token) = extract_bearer_token(&headers) else {
        return domain_error_response(&state.metrics, DomainError::Unauthorized);
    };
    match state.store.end_excursion(excursion_id, token) {
        Ok(()) => {
            info!(%excursion_id, "excursion ended by host");
            StatusCode::NO_CONTENT.into_response()
        }
        Err(err) => domain_error_response(&state.metrics, err),
    }
}

async fn leave_excursion(
    State(state): State<AppState>,
    Path(excursion_id): Path<Uuid>,
    headers: HeaderMap,
) -> Response {
    let Some(token) = extract_bearer_token(&headers) else {
        return domain_error_response(&state.metrics, DomainError::Unauthorized);
    };
    match state.store.leave_excursion(excursion_id, token) {
        Ok(()) => {
            info!(%excursion_id, "participant left excursion");
            StatusCode::NO_CONTENT.into_response()
        }
        Err(err) => domain_error_response(&state.metrics, err),
    }
}

async fn sync_excursion(
    State(state): State<AppState>,
    Path(excursion_id): Path<Uuid>,
    headers: HeaderMap,
    Json(payload): Json<SyncInput>,
) -> Response {
    let Some(token) = extract_bearer_token(&headers) else {
        return domain_error_response(&state.metrics, DomainError::Unauthorized);
    };
    match state.store.sync_excursion(excursion_id, token, payload) {
        Ok(output) => (StatusCode::OK, Json(output)).into_response(),
        Err(err) => domain_error_response(&state.metrics, err),
    }
}

fn extract_bearer_token(headers: &HeaderMap) -> Option<&str> {
    let value = headers.get("authorization")?.to_str().ok()?;
    let token = value.strip_prefix("Bearer ")?.trim();
    if token.is_empty() {
        None
    } else {
        Some(token)
    }
}

fn extract_client_key(
    store: &ExcursionStore,
    headers: &HeaderMap,
    connect_info: Option<ConnectInfo<SocketAddr>>,
    trust_proxy_headers: bool,
) -> RateLimitKey {
    if trust_proxy_headers {
        for header in ["fly-client-ip", "cf-connecting-ip", "x-forwarded-for"] {
            if let Some(val) = headers.get(header).and_then(|v| v.to_str().ok()) {
                if let Some(first) = val
                    .split(',')
                    .next()
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                {
                    return store.rate_limit_key(first);
                }
            }
        }
    }
    let peer = connect_info
        .map(|ConnectInfo(addr)| addr.ip().to_string())
        .unwrap_or_else(|| "unknown".to_string());
    store.rate_limit_key(&peer)
}

fn domain_error_response(metrics: &Metrics, err: DomainError) -> Response {
    metrics.record_error(err.code());
    let (status, message) = match err {
        DomainError::InvalidDisplayName => (
            StatusCode::BAD_REQUEST,
            "display_name must be between 1 and 32 characters",
        ),
        DomainError::InvalidPosition => (
            StatusCode::BAD_REQUEST,
            "position coordinates or metadata are out of bounds",
        ),
        DomainError::UnsupportedVersion => {
            (StatusCode::BAD_REQUEST, "unsupported protocol version")
        }
        DomainError::ExcursionNotFound => (StatusCode::NOT_FOUND, "excursion not found"),
        DomainError::ExcursionFull => (
            StatusCode::CONFLICT,
            "excursion has reached the 30-participant limit",
        ),
        DomainError::RateLimited => (
            StatusCode::TOO_MANY_REQUESTS,
            "too many requests; please try again shortly",
        ),
        DomainError::Unauthorized => (StatusCode::UNAUTHORIZED, "unauthorized"),
        DomainError::Forbidden => (
            StatusCode::FORBIDDEN,
            "only the Host can perform this action",
        ),
    };
    (status, Json(ErrorResponse { error: message })).into_response()
}
