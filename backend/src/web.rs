use axum::http::{header, HeaderValue, StatusCode};
use axum::response::{IntoResponse, Response};

const INDEX_HTML: &str = include_str!("../web/index.html");
const STYLES_CSS: &str = include_str!("../web/styles.css");
const CORE_JS: &str = include_str!("../web/core.js");
const APP_JS: &str = include_str!("../web/app.js");
const ICON_SVG: &str = include_str!("../web/icon.svg");
const MANIFEST_JSON: &str = include_str!("../web/manifest.webmanifest");

const CSP_HEADER: &str = "default-src 'self'; img-src 'self' data:; style-src 'self'; script-src 'self'; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'";
const PERMISSIONS_POLICY: &str =
    "geolocation=(self), magnetometer=(self), accelerometer=(self), gyroscope=(self)";

fn static_asset(content_type: &'static str, body: &'static str) -> Response {
    let mut response =
        (StatusCode::OK, [(header::CONTENT_TYPE, content_type)], body).into_response();
    let headers = response.headers_mut();
    headers.insert(
        header::CONTENT_SECURITY_POLICY,
        HeaderValue::from_static(CSP_HEADER),
    );
    headers.insert(
        header::X_CONTENT_TYPE_OPTIONS,
        HeaderValue::from_static("nosniff"),
    );
    headers.insert(
        header::REFERRER_POLICY,
        HeaderValue::from_static("no-referrer"),
    );
    headers.insert(
        header::HeaderName::from_static("permissions-policy"),
        HeaderValue::from_static(PERMISSIONS_POLICY),
    );
    headers.insert(header::CACHE_CONTROL, HeaderValue::from_static("no-cache"));
    response
}

pub async fn index() -> Response {
    static_asset("text/html; charset=utf-8", INDEX_HTML)
}

pub async fn styles() -> Response {
    static_asset("text/css; charset=utf-8", STYLES_CSS)
}

pub async fn core_js() -> Response {
    static_asset("application/javascript; charset=utf-8", CORE_JS)
}

pub async fn app_js() -> Response {
    static_asset("application/javascript; charset=utf-8", APP_JS)
}

pub async fn icon_svg() -> Response {
    static_asset("image/svg+xml", ICON_SVG)
}

pub async fn manifest() -> Response {
    static_asset("application/manifest+json; charset=utf-8", MANIFEST_JSON)
}
