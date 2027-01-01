use std::net::SocketAddr;

use lodestar_backend::{build_routers_with_config, ExcursionStore, HttpConfig};
use tokio::net::TcpListener;
use tracing::info;
use tracing_subscriber::EnvFilter;

#[tokio::main]
async fn main() {
    tracing_subscriber::fmt()
        .json()
        .with_env_filter(
            EnvFilter::try_from_default_env().unwrap_or_else(|_| EnvFilter::new("info")),
        )
        .init();

    let port: u16 = std::env::var("PORT")
        .ok()
        .and_then(|value| value.parse().ok())
        .unwrap_or(8080);

    let metrics_port: u16 = std::env::var("METRICS_PORT")
        .ok()
        .and_then(|value| value.parse().ok())
        .unwrap_or(9091);

    assert_ne!(
        port, metrics_port,
        "METRICS_PORT must differ from public PORT"
    );

    let trust_proxy_headers = matches!(
        std::env::var("TRUST_PROXY_HEADERS").as_deref(),
        Ok("1" | "true" | "TRUE")
    );

    let addr = SocketAddr::from(([0, 0, 0, 0], port));
    let metrics_addr = SocketAddr::from(([0, 0, 0, 0], metrics_port));
    let listener = TcpListener::bind(addr)
        .await
        .expect("failed to bind TCP listener");
    let metrics_listener = TcpListener::bind(metrics_addr)
        .await
        .expect("failed to bind metrics TCP listener");

    info!(
        %addr,
        %metrics_addr,
        trust_proxy_headers,
        "lodestar backend listening"
    );

    let store = ExcursionStore::new();
    let reaper_handle = store.spawn_ttl_reaper(std::time::Duration::from_secs(60));
    let (public_app, metrics_app) = build_routers_with_config(
        store,
        HttpConfig {
            trust_proxy_headers,
        },
    );

    let (shutdown_tx, mut shutdown_rx_public) = tokio::sync::watch::channel(false);
    let mut shutdown_rx_metrics = shutdown_tx.subscribe();

    let public_server = axum::serve(
        listener,
        public_app.into_make_service_with_connect_info::<SocketAddr>(),
    )
    .with_graceful_shutdown(async move {
        let _ = shutdown_rx_public.wait_for(|v| *v).await;
    });

    let metrics_server =
        axum::serve(metrics_listener, metrics_app).with_graceful_shutdown(async move {
            let _ = shutdown_rx_metrics.wait_for(|v| *v).await;
        });

    tokio::spawn(async move {
        shutdown_signal().await;
        let _ = shutdown_tx.send(true);
    });

    tokio::try_join!(public_server, metrics_server).expect("server exited with error");
    reaper_handle.abort();
}

async fn shutdown_signal() {
    let ctrl_c = async {
        let _ = tokio::signal::ctrl_c().await;
    };

    #[cfg(unix)]
    let terminate = async {
        if let Ok(mut sig) =
            tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate())
        {
            sig.recv().await;
        }
    };

    #[cfg(not(unix))]
    let terminate = std::future::pending::<()>();

    tokio::select! {
        () = ctrl_c => {},
        () = terminate => {},
    }
    info!("shutdown signal received");
}
