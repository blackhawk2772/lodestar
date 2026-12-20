#!/usr/bin/env bash
set -euo pipefail

# Rootless Podman dev backend runner (zero host Rust install required).
# Uses a persistent Cargo registry volume (lodestar-cargo-cache) and --network host.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

RUST_IMAGE="docker.io/library/rust:1-bookworm@sha256:06c6f058ead65e977c85a8efe6896e543d0785db44c185831733b58ec74084cd"
PORT="${PORT:-8080}"
RUST_LOG="${RUST_LOG:-info}"
TRUST_PROXY_HEADERS="${TRUST_PROXY_HEADERS:-false}"

tty_flags=()
if [[ -t 0 && -t 1 ]]; then
    tty_flags=(-it)
fi

exec podman run --rm "${tty_flags[@]}" \
    --name lodestar-dev-backend \
    --network host \
    --userns=keep-id \
    -e "PORT=${PORT}" \
    -e "RUST_LOG=${RUST_LOG}" \
    -e "TRUST_PROXY_HEADERS=${TRUST_PROXY_HEADERS}" \
    -e "CARGO_HOME=/cargo" \
    -v "${REPO_ROOT}:/workspace:z" \
    -v "lodestar-cargo-cache:/cargo" \
    -w /workspace \
    "${RUST_IMAGE}" \
    cargo run --locked --manifest-path backend/Cargo.toml
