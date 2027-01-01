use axum::body::Body;
use axum::http::{header, Request, StatusCode};
use http_body_util::BodyExt;
use lodestar_backend::{build_routers_with_config, ExcursionStore, HttpConfig};
use serde_json::{json, Value};
use tower::ServiceExt;

async fn get_resp(app: &axum::Router, uri: &str) -> (StatusCode, axum::http::HeaderMap, String) {
    let req = Request::builder().uri(uri).body(Body::empty()).unwrap();
    let resp = app.clone().oneshot(req).await.unwrap();
    let status = resp.status();
    let headers = resp.headers().clone();
    let bytes = resp.into_body().collect().await.unwrap().to_bytes();
    (status, headers, String::from_utf8(bytes.to_vec()).unwrap())
}

async fn post_json(
    app: &axum::Router,
    uri: &str,
    bearer: Option<&str>,
    body: Value,
) -> (StatusCode, Value) {
    let mut builder = Request::builder()
        .method("POST")
        .uri(uri)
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
async fn web_join_routes_serve_assets_with_strict_security_headers() {
    let (app, metrics_app) =
        build_routers_with_config(ExcursionStore::new(), HttpConfig::default());

    for path in ["/", "/join", "/join/K7M9PX"] {
        let (status, headers, body) = get_resp(&app, path).await;
        assert_eq!(status, StatusCode::OK, "path {path}");
        assert!(
            headers
                .get(header::CONTENT_TYPE)
                .unwrap()
                .to_str()
                .unwrap()
                .starts_with("text/html"),
            "html content-type for {path}"
        );
        assert!(headers.get(header::CONTENT_SECURITY_POLICY).is_some());
        assert_eq!(
            headers
                .get(header::REFERRER_POLICY)
                .unwrap()
                .to_str()
                .unwrap(),
            "no-referrer"
        );
        assert_eq!(
            headers
                .get(header::X_CONTENT_TYPE_OPTIONS)
                .unwrap()
                .to_str()
                .unwrap(),
            "nosniff"
        );
        assert!(body.contains("Lodestar"));
    }

    for (path, expected_ct) in [
        ("/web/styles.css", "text/css"),
        ("/web/core.js", "application/javascript"),
        ("/web/app.js", "application/javascript"),
        ("/web/icon.svg", "image/svg+xml"),
        ("/manifest.webmanifest", "application/manifest+json"),
    ] {
        let (status, headers, body) = get_resp(&app, path).await;
        assert_eq!(status, StatusCode::OK, "asset {path}");
        assert!(
            headers
                .get(header::CONTENT_TYPE)
                .unwrap()
                .to_str()
                .unwrap()
                .starts_with(expected_ct),
            "content-type for {path}"
        );
        assert!(!body.is_empty());
    }

    // Never reflect path parameters into HTML (prevents reflected XSS).
    let (xss_status, _, xss_body) = get_resp(&app, "/join/%3Cscript%3Ealert(1)%3Cscript%3E").await;
    assert_eq!(xss_status, StatusCode::OK);
    assert!(!xss_body.contains("<script>alert(1)"));
    assert!(!xss_body.contains("alert(1)"));

    let (xss_slash_status, _, xss_slash_body) =
        get_resp(&app, "/join/%3Cscript%3Ealert(1)%3C/script%3E").await;
    assert_eq!(xss_slash_status, StatusCode::NOT_FOUND);
    assert!(!xss_slash_body.contains("alert(1)"));

    // Metrics must record matched route pattern, never the join code value.
    let (m_status, _, metrics_text) = get_resp(&metrics_app, "/metrics").await;
    assert_eq!(m_status, StatusCode::OK);
    assert!(metrics_text.contains(r#"route="/join/{code}""#));
    assert!(!metrics_text.contains("K7M9PX"));
}

#[tokio::test]
async fn web_client_flow_create_open_link_join_sync_and_leave() {
    let (app, _) = build_routers_with_config(ExcursionStore::new(), HttpConfig::default());

    let (status, host) = post_json(
        &app,
        "/v1/excursions",
        None,
        json!({"display_name": "Host"}),
    )
    .await;
    assert_eq!(status, StatusCode::CREATED);
    let join_code = host["join_code"].as_str().unwrap();

    // Friend taps share link in browser
    let (page_status, _, _) = get_resp(&app, &format!("/join/{join_code}")).await;
    assert_eq!(page_status, StatusCode::OK);

    // Joins via REST API
    let (join_status, guest) = post_json(
        &app,
        "/v1/excursions/join",
        None,
        json!({"join_code": join_code, "display_name": "iPhone Friend"}),
    )
    .await;
    assert_eq!(join_status, StatusCode::OK);
    let exc_id = guest["excursion_id"].as_str().unwrap();
    let guest_token = guest["session_token"].as_str().unwrap();

    // Syncs position via HTTP Sync
    let (sync_status, sync_body) = post_json(
        &app,
        &format!("/v1/excursions/{exc_id}/sync"),
        Some(guest_token),
        json!({
            "v": 1,
            "is_paused": false,
            "position": {
                "lat": 40.4168,
                "lng": -3.7038,
                "accuracy_m": 8.0,
                "recorded_at": "2027-01-01T18:00:00Z"
            }
        }),
    )
    .await;
    assert_eq!(sync_status, StatusCode::OK);
    assert_eq!(sync_body["participants"].as_array().unwrap().len(), 2);

    // Leaves cleanly
    let (leave_status, _) = post_json(
        &app,
        &format!("/v1/excursions/{exc_id}/leave"),
        Some(guest_token),
        json!({}),
    )
    .await;
    assert_eq!(leave_status, StatusCode::NO_CONTENT);
}
