#!/usr/bin/env python3
"""Gate Fly.io backend deploys so non-backend pushes or live Excursions are not wiped.

Uses Python 3 standard library only (zero pip dependencies).
Never logs tokens, secrets, coordinates, or IP addresses.
"""

from __future__ import annotations

import argparse
import os
import subprocess
import sys
import time
import urllib.error
from typing import Callable

from export_daily_metrics import extract_scalar, query_fly_prometheus

DEPLOY_PATH_PREFIXES = ("backend/", "deploy/")


def should_deploy_for_paths(changed_paths: list[str]) -> bool:
    for raw in changed_paths:
        path = raw.strip().lstrip("./")
        if any(path.startswith(prefix) for prefix in DEPLOY_PATH_PREFIXES):
            return True
    return False


def evaluate_deploy_gate(
    changed_paths: list[str],
    event_name: str,
    force_deploy: bool,
    active_excursions: int | None,
) -> tuple[bool, str]:
    if event_name != "workflow_dispatch" and not should_deploy_for_paths(changed_paths):
        return (
            False,
            "No backend/ or deploy/ files changed; skipping Fly.io deploy to preserve in-memory Excursions.",
        )
    if not force_deploy and active_excursions is not None and active_excursions > 0:
        return (
            False,
            f"Skipping Fly.io deploy: {active_excursions} active Excursion(s) in RAM. "
            "Re-run via workflow_dispatch with force_deploy=true to override.",
        )
    return (True, "Safe to deploy backend to Fly.io.")


def get_changed_paths(before: str, sha: str) -> list[str]:
    if not before or not sha or set(before) == {"0"}:
        return []
    proc = subprocess.run(
        ["git", "diff", "--name-only", f"{before}..{sha}"],
        capture_output=True,
        text=True,
        check=True,
    )
    return [line.strip() for line in proc.stdout.splitlines() if line.strip()]


def fetch_active_excursions(
    org_slug: str,
    fly_token: str,
    query_fn: Callable[[str, str, str, int], list[dict]] = query_fly_prometheus,
) -> int | None:
    if not org_slug.strip() or not fly_token.strip():
        print(
            "::warning::Active-Excursion check skipped: FLY_ORG_SLUG or FLY_METRICS_TOKEN/FLY_API_TOKEN is not set."
        )
        return None
    try:
        results = query_fn(
            org_slug.strip(),
            fly_token.strip(),
            "max(lodestar_active_excursions)",
            int(time.time()),
        )
    except (RuntimeError, urllib.error.URLError, TimeoutError) as exc:
        print(f"::warning::Active-Excursion check skipped: {exc}")
        return None
    return int(round(extract_scalar(results)))


def write_github_output(should_deploy: bool) -> None:
    output_path = os.environ.get("GITHUB_OUTPUT", "").strip()
    if not output_path:
        return
    with open(output_path, "a", encoding="utf-8") as fh:
        fh.write(f"should_deploy={'true' if should_deploy else 'false'}\n")


def write_step_summary(should_deploy: bool, reason: str) -> None:
    summary_path = os.environ.get("GITHUB_STEP_SUMMARY", "").strip()
    if not summary_path:
        return
    icon = "Deploy proceeding" if should_deploy else "Deploy skipped"
    with open(summary_path, "a", encoding="utf-8") as fh:
        fh.write(f"### Fly.io Deploy Safety Gate — {icon}\n\n{reason}\n\n")


def parse_bool(raw: str) -> bool:
    return raw.strip().lower() in ("1", "true", "yes")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--event", default=os.environ.get("GITHUB_EVENT_NAME", "push"))
    parser.add_argument("--before", default="")
    parser.add_argument("--sha", default="HEAD")
    parser.add_argument("--force", default="false")
    args = parser.parse_args(argv)

    force_deploy = parse_bool(args.force)
    changed_paths: list[str] = []
    if args.event != "workflow_dispatch":
        try:
            changed_paths = get_changed_paths(args.before, args.sha)
        except subprocess.CalledProcessError as exc:
            print(f"::warning::Could not diff {args.before}..{args.sha}: {exc}; allowing path check fallback.")
            changed_paths = ["backend/"]

    active_excursions: int | None = None
    if args.event == "workflow_dispatch" or should_deploy_for_paths(changed_paths):
        if not force_deploy:
            active_excursions = fetch_active_excursions(
                os.environ.get("FLY_ORG_SLUG", ""),
                os.environ.get("FLY_API_TOKEN", ""),
            )

    should_deploy, reason = evaluate_deploy_gate(
        changed_paths=changed_paths,
        event_name=args.event,
        force_deploy=force_deploy,
        active_excursions=active_excursions,
    )
    print(reason)
    write_github_output(should_deploy)
    write_step_summary(should_deploy, reason)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
