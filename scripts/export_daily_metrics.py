#!/usr/bin/env python3
"""Export one daily zero-PII aggregate row from Fly.io Prometheus to Google Sheets.

Uses Python 3 standard library + `openssl` CLI only (zero pip dependencies).
Never logs or persists secrets, tokens, IP addresses, or coordinates.
"""

from __future__ import annotations

import argparse
import base64
import datetime as dt
import json
import math
import os
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
from typing import Any, Callable

DAILY_HEADERS = [
    "date_utc",
    "excursions_created",
    "hosts_joined",
    "guests_joined",
    "total_participants",
    "completed_host_ended",
    "completed_all_left",
    "completed_expired",
    "solo_excursions",
    "group_excursions",
    "median_duration_min",
    "peak_active_excursions",
    "peak_active_participants",
    "positions_received",
    "sync_unchanged_pct",
    "top_countries",
]

SHEETS_SCOPE = "https://www.googleapis.com/auth/spreadsheets"
TOKEN_URL = "https://oauth2.googleapis.com/token"
SHEETS_API_BASE = "https://sheets.googleapis.com/v4/spreadsheets"


def b64url_encode(raw: bytes) -> str:
    return base64.urlsafe_b64encode(raw).rstrip(b"=").decode("ascii")


def build_jwt_assertion(
    service_account: dict[str, Any],
    signer: Callable[[bytes, str], bytes],
    now_epoch: int | None = None,
    scope: str = SHEETS_SCOPE,
    token_url: str = TOKEN_URL,
) -> str:
    iat = int(time.time()) if now_epoch is None else int(now_epoch)
    header = {"alg": "RS256", "typ": "JWT"}
    claims = {
        "iss": service_account["client_email"],
        "scope": scope,
        "aud": token_url,
        "iat": iat,
        "exp": iat + 3600,
    }
    encoded_header = b64url_encode(
        json.dumps(header, separators=(",", ":"), sort_keys=True).encode("utf-8")
    )
    encoded_claims = b64url_encode(
        json.dumps(claims, separators=(",", ":"), sort_keys=True).encode("utf-8")
    )
    signing_input = f"{encoded_header}.{encoded_claims}".encode("ascii")
    signature = signer(signing_input, service_account["private_key"])
    return f"{encoded_header}.{encoded_claims}.{b64url_encode(signature)}"


def sign_rs256_openssl(payload: bytes, private_key_pem: str) -> bytes:
    with tempfile.TemporaryDirectory() as tmpdir:
        key_path = os.path.join(tmpdir, "sa.pem")
        fd = os.open(key_path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        try:
            os.write(fd, private_key_pem.encode("utf-8"))
        finally:
            os.close(fd)
        proc = subprocess.run(
            ["openssl", "dgst", "-sha256", "-sign", key_path],
            input=payload,
            capture_output=True,
            check=True,
        )
        return proc.stdout


def exchange_access_token(service_account: dict[str, Any]) -> str:
    assertion = build_jwt_assertion(service_account, sign_rs256_openssl)
    data = urllib.parse.urlencode(
        {
            "grant_type": "urn:ietf:params:oauth:grant-type:jwt-bearer",
            "assertion": assertion,
        }
    ).encode("utf-8")
    req = urllib.request.Request(
        TOKEN_URL,
        data=data,
        method="POST",
        headers={"Content-Type": "application/x-www-form-urlencoded"},
    )
    with urllib.request.urlopen(req, timeout=15) as resp:
        body = json.loads(resp.read().decode("utf-8"))
    return str(body["access_token"])


def build_fly_auth_header(token: str) -> str:
    cleaned = token.strip()
    if cleaned.startswith("FlyV1 ") or cleaned.startswith("Bearer "):
        return cleaned
    return f"Bearer {cleaned}"


def query_fly_prometheus(
    org_slug: str,
    fly_token: str,
    promql: str,
    eval_epoch: int,
) -> list[dict[str, Any]]:
    params = urllib.parse.urlencode({"query": promql, "time": str(eval_epoch)})
    url = f"https://api.fly.io/prometheus/{urllib.parse.quote(org_slug, safe='')}/api/v1/query?{params}"
    req = urllib.request.Request(
        url,
        headers={"Authorization": build_fly_auth_header(fly_token)},
    )
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            payload = json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as exc:
        if exc.code in (401, 403):
            hint = (
                "Check FLY_ORG_SLUG and ensure FLY_METRICS_TOKEN (or FLY_API_TOKEN) "
                "is a read-only org token with Prometheus query access."
            )
        elif exc.code == 404:
            hint = "Check FLY_ORG_SLUG (usually 'personal' or the slug from fly.io/dashboard/<org>)."
        else:
            hint = "Check Fly.io Prometheus API availability and retry."
        raise RuntimeError(f"Fly.io Prometheus HTTP {exc.code}: {hint}") from None
    if payload.get("status") != "success":
        raise RuntimeError(f"Prometheus query failed: {promql}")
    return list(payload.get("data", {}).get("result", []))


def extract_scalar(results: list[dict[str, Any]]) -> float:
    if not results:
        return 0.0
    value = results[0].get("value")
    if not isinstance(value, list) or len(value) < 2:
        return 0.0
    try:
        num = float(value[1])
    except (TypeError, ValueError):
        return 0.0
    if not math.isfinite(num):
        return 0.0
    return max(0.0, num)


def format_top_countries(results: list[dict[str, Any]]) -> str:
    pairs: list[tuple[str, int]] = []
    for item in results:
        country = str(item.get("metric", {}).get("country", "")).strip()
        if not country:
            continue
        value = item.get("value")
        if not isinstance(value, list) or len(value) < 2:
            continue
        try:
            count = int(round(max(0.0, float(value[1]))))
        except (TypeError, ValueError):
            continue
        if count > 0:
            pairs.append((country, count))
    pairs.sort(key=lambda entry: (-entry[1], entry[0]))
    return ", ".join(f"{code}:{count}" for code, count in pairs[:5])


def build_daily_row(
    date_utc: str,
    query_fn: Callable[[str], list[dict[str, Any]]],
) -> list[Any]:
    excursions_created = int(
        round(extract_scalar(query_fn("sum(increase(lodestar_excursions_created_total[24h]))")))
    )
    hosts_joined = int(
        round(
            extract_scalar(
                query_fn('sum(increase(lodestar_participants_joined_total{role="host"}[24h]))')
            )
        )
    )
    guests_joined = int(
        round(
            extract_scalar(
                query_fn('sum(increase(lodestar_participants_joined_total{role="guest"}[24h]))')
            )
        )
    )
    total_participants = hosts_joined + guests_joined

    completed_host_ended = int(
        round(
            extract_scalar(
                query_fn(
                    'sum(increase(lodestar_excursions_completed_total{reason="host_ended"}[24h]))'
                )
            )
        )
    )
    completed_all_left = int(
        round(
            extract_scalar(
                query_fn(
                    'sum(increase(lodestar_excursions_completed_total{reason="all_left"}[24h]))'
                )
            )
        )
    )
    completed_expired = int(
        round(
            extract_scalar(
                query_fn(
                    'sum(increase(lodestar_excursions_completed_total{reason="expired"}[24h]))'
                )
            )
        )
    )

    solo_excursions = int(
        round(
            extract_scalar(
                query_fn(
                    'sum(increase(lodestar_excursion_peak_participants_bucket{le="1"}[24h]))'
                )
            )
        )
    )
    completed_peak_count = int(
        round(
            extract_scalar(
                query_fn("sum(increase(lodestar_excursion_peak_participants_count[24h]))")
            )
        )
    )
    group_excursions = max(0, completed_peak_count - solo_excursions)

    median_duration_sec = extract_scalar(
        query_fn(
            "histogram_quantile(0.5, sum by (le) "
            "(increase(lodestar_excursion_duration_seconds_bucket[24h])))"
        )
    )
    median_duration_min = round(median_duration_sec / 60.0, 1) if median_duration_sec > 0 else 0

    peak_active_excursions = int(
        round(extract_scalar(query_fn("max_over_time(lodestar_active_excursions[24h])")))
    )
    peak_active_participants = int(
        round(extract_scalar(query_fn("max_over_time(lodestar_active_participants[24h])")))
    )
    positions_received = int(
        round(extract_scalar(query_fn("sum(increase(lodestar_positions_received_total[24h]))")))
    )

    snapshot_count = extract_scalar(
        query_fn('sum(increase(lodestar_sync_responses_total{outcome="snapshot"}[24h]))')
    )
    unchanged_count = extract_scalar(
        query_fn('sum(increase(lodestar_sync_responses_total{outcome="unchanged"}[24h]))')
    )
    total_sync = snapshot_count + unchanged_count
    sync_unchanged_pct = round(100.0 * unchanged_count / total_sync, 1) if total_sync > 0 else 0.0

    top_countries = format_top_countries(
        query_fn(
            "topk(5, sum by (country) (increase(lodestar_requests_by_country_total[24h])))"
        )
    )

    return [
        date_utc,
        excursions_created,
        hosts_joined,
        guests_joined,
        total_participants,
        completed_host_ended,
        completed_all_left,
        completed_expired,
        solo_excursions,
        group_excursions,
        median_duration_min,
        peak_active_excursions,
        peak_active_participants,
        positions_received,
        sync_unchanged_pct,
        top_countries,
    ]


def fetch_existing_dates(spreadsheet_id: str, access_token: str) -> set[str]:
    range_ref = urllib.parse.quote("Daily!A:A", safe="!")
    url = f"{SHEETS_API_BASE}/{urllib.parse.quote(spreadsheet_id, safe='')}/values/{range_ref}"
    req = urllib.request.Request(
        url,
        headers={"Authorization": f"Bearer {access_token}"},
    )
    try:
        with urllib.request.urlopen(req, timeout=15) as resp:
            payload = json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as exc:
        if exc.code == 403:
            hint = (
                "Share the spreadsheet as Editor with the service account client_email "
                "and verify Google Sheets API is enabled in your GCP project."
            )
        elif exc.code == 404:
            hint = "Check METRICS_SPREADSHEET_ID and verify the 'Daily' tab exists."
        else:
            hint = "Verify Google Sheets API access and retry."
        raise RuntimeError(f"Google Sheets read HTTP {exc.code}: {hint}") from None
    dates: set[str] = set()
    for row in payload.get("values", []):
        if row and str(row[0]).strip():
            dates.add(str(row[0]).strip())
    return dates


def append_row_to_sheet(spreadsheet_id: str, access_token: str, row: list[Any]) -> None:
    range_ref = urllib.parse.quote("Daily!A:P", safe="!:")
    params = urllib.parse.urlencode(
        {"valueInputOption": "USER_ENTERED", "insertDataOption": "INSERT_ROWS"}
    )
    url = (
        f"{SHEETS_API_BASE}/{urllib.parse.quote(spreadsheet_id, safe='')}"
        f"/values/{range_ref}:append?{params}"
    )
    body = json.dumps({"values": [row]}).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=body,
        method="POST",
        headers={
            "Authorization": f"Bearer {access_token}",
            "Content-Type": "application/json",
        },
    )
    try:
        with urllib.request.urlopen(req, timeout=15) as resp:
            resp.read()
    except urllib.error.HTTPError as exc:
        if exc.code == 403:
            hint = (
                "Share the spreadsheet as Editor with the service account client_email "
                "and verify Google Sheets API is enabled in your GCP project."
            )
        elif exc.code == 404:
            hint = "Check METRICS_SPREADSHEET_ID and verify the 'Daily' tab exists."
        else:
            hint = "Verify Google Sheets API access and retry."
        raise RuntimeError(f"Google Sheets append HTTP {exc.code}: {hint}") from None


def format_step_summary(date_utc: str, row: list[Any], appended: bool) -> str:
    mapped = dict(zip(DAILY_HEADERS, row))
    status = "Appended" if appended else "Skipped (already recorded)"
    return (
        f"### Lodestar Daily Metrics — {date_utc}\n\n"
        f"| Field | Value |\n"
        f"| --- | --- |\n"
        f"| Status | {status} |\n"
        f"| Excursions Created | {mapped['excursions_created']} |\n"
        f"| Total Participants | {mapped['total_participants']} |\n"
        f"| Peak Active Excursions | {mapped['peak_active_excursions']} |\n"
        f"| Peak Active Participants | {mapped['peak_active_participants']} |\n"
        f"| Sync Unchanged % | {mapped['sync_unchanged_pct']}% |\n"
    )


def write_step_summary(markdown: str) -> None:
    summary_path = os.environ.get("GITHUB_STEP_SUMMARY", "").strip()
    if not summary_path:
        return
    with open(summary_path, "a", encoding="utf-8") as fh:
        fh.write(markdown + "\n")


def append_daily_row_idempotent(
    date_utc: str,
    row: list[Any],
    fetch_dates_fn: Callable[[], set[str]],
    append_fn: Callable[[list[Any]], None],
) -> bool:
    if date_utc in fetch_dates_fn():
        return False
    append_fn(row)
    return True


def parse_target_date(raw: str | None) -> tuple[str, int]:
    if raw and raw.strip():
        target = dt.date.fromisoformat(raw.strip())
    else:
        target = dt.datetime.now(dt.timezone.utc).date() - dt.timedelta(days=1)
    end_of_day = dt.datetime(
        target.year, target.month, target.day, 23, 59, 59, tzinfo=dt.timezone.utc
    )
    return target.isoformat(), int(end_of_day.timestamp())


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--date",
        default=os.environ.get("METRICS_DATE", ""),
        help="Target UTC date YYYY-MM-DD (defaults to yesterday UTC).",
    )
    parser.add_argument(
        "--dry-run",
        action="store_true",
        help="Query Fly.io Prometheus and print the row without writing to Google Sheets.",
    )
    args = parser.parse_args(argv)

    required = ["FLY_API_TOKEN", "FLY_ORG_SLUG"]
    if not args.dry_run:
        required.extend(["GOOGLE_SERVICE_ACCOUNT_JSON", "METRICS_SPREADSHEET_ID"])
    missing = [name for name in required if not os.environ.get(name, "").strip()]
    if missing:
        print(
            f"ERROR: Missing required environment variable(s): {', '.join(missing)}",
            file=sys.stderr,
        )
        return 1

    date_utc, eval_epoch = parse_target_date(args.date)
    fly_token = os.environ["FLY_API_TOKEN"].strip()
    org_slug = os.environ["FLY_ORG_SLUG"].strip()

    try:
        row = build_daily_row(
            date_utc,
            lambda q: query_fly_prometheus(org_slug, fly_token, q, eval_epoch),
        )

        if args.dry_run:
            print(json.dumps(dict(zip(DAILY_HEADERS, row)), indent=2))
            return 0

        spreadsheet_id = os.environ["METRICS_SPREADSHEET_ID"].strip()
        try:
            service_account = json.loads(os.environ["GOOGLE_SERVICE_ACCOUNT_JSON"])
        except json.JSONDecodeError:
            raise RuntimeError(
                "GOOGLE_SERVICE_ACCOUNT_JSON is not valid JSON. Paste the full downloaded service account key file."
            ) from None
        try:
            access_token = exchange_access_token(service_account)
        except urllib.error.HTTPError as exc:
            raise RuntimeError(
                f"Google OAuth token exchange HTTP {exc.code}: verify GOOGLE_SERVICE_ACCOUNT_JSON key is valid and active."
            ) from None

        appended = append_daily_row_idempotent(
            date_utc=date_utc,
            row=row,
            fetch_dates_fn=lambda: fetch_existing_dates(spreadsheet_id, access_token),
            append_fn=lambda r: append_row_to_sheet(spreadsheet_id, access_token, r),
        )
    except RuntimeError as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1

    write_step_summary(format_step_summary(date_utc, row, appended))
    if appended:
        print(f"Appended daily metrics row for {date_utc}.")
    else:
        print(f"Row for {date_utc} already exists in Daily!A:A; skipping.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
