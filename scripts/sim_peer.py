#!/usr/bin/env python3
"""Zero-dependency simulated peer Target for Lodestar.

Joins an active Excursion by 6-character Crockford Base32 join code and publishes
a moving Target Position over HTTPS sync (POST /v1/excursions/{id}/sync) so the
compass ring, bezel pips, and focus-lock arrow can be exercised live with a single device.
"""

from __future__ import annotations

import argparse
from dataclasses import dataclass
from datetime import datetime, timezone
import json
import math
import sys
import time
from typing import Any
import urllib.error
import urllib.request

EARTH_RADIUS_M = 6_371_000.0


@dataclass(frozen=True)
class OrbitConfig:
    center_lat: float
    center_lng: float
    radius_m: float
    alt_m: float | None = 120.0


def orbit_position(
    orbit: OrbitConfig,
    bearing_deg: float,
    accuracy_m: float = 5.0,
    recorded_at: str | None = None,
) -> dict[str, Any]:
    """Compute a PositionInput payload orbiting the configured center."""
    lat1 = math.radians(orbit.center_lat)
    lng1 = math.radians(orbit.center_lng)
    bearing = math.radians(bearing_deg)
    ang_dist = orbit.radius_m / EARTH_RADIUS_M

    sin_lat2 = math.sin(lat1) * math.cos(ang_dist) + math.cos(lat1) * math.sin(
        ang_dist
    ) * math.cos(bearing)
    lat2 = math.asin(max(-1.0, min(1.0, sin_lat2)))
    lng2 = lng1 + math.atan2(
        math.sin(bearing) * math.sin(ang_dist) * math.cos(lat1),
        math.cos(ang_dist) - math.sin(lat1) * math.sin(lat2),
    )

    lng_deg = ((math.degrees(lng2) + 180.0) % 360.0) - 180.0
    ts = recorded_at or datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    payload: dict[str, Any] = {
        "lat": round(math.degrees(lat2), 6),
        "lng": round(lng_deg, 6),
        "heading_deg": round((bearing_deg + 90.0) % 360.0, 2),
        "accuracy_m": accuracy_m,
        "recorded_at": ts,
    }
    if orbit.alt_m is not None:
        payload["alt_m"] = round(orbit.alt_m, 2)
    return payload


def join_excursion(base_url: str, join_code: str, display_name: str) -> dict[str, Any]:
    url = base_url.rstrip("/") + "/v1/excursions/join"
    body = json.dumps(
        {"join_code": join_code, "display_name": display_name}
    ).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=body,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=10) as resp:
        return json.loads(resp.read().decode("utf-8"))


def sync_excursion(
    base_url: str,
    excursion_id: str,
    bearer_token: str,
    position: dict[str, Any] | None = None,
    is_paused: bool = False,
    since_revision: int | None = None,
) -> dict[str, Any]:
    """Send one compact POST /v1/excursions/{id}/sync tick."""
    url = f"{base_url.rstrip('/')}/v1/excursions/{excursion_id}/sync"
    payload: dict[str, Any] = {"v": 1, "is_paused": is_paused}
    if position is not None:
        payload["position"] = position
    if since_revision is not None:
        payload["since_revision"] = since_revision
    body = json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=body,
        headers={
            "Content-Type": "application/json",
            "Authorization": f"Bearer {bearer_token}",
        },
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=10) as resp:
        return json.loads(resp.read().decode("utf-8"))


def run_simulated_peer(
    base_url: str,
    join_code: str,
    display_name: str,
    orbit: OrbitConfig,
    interval_secs: float,
    step_deg: float,
    count: int | None = None,
) -> int:
    joined = join_excursion(base_url, join_code, display_name)
    excursion_id = joined["excursion_id"]
    participant_id = joined["participant_id"]
    token = joined["session_token"]

    print(
        f"Joined Excursion {excursion_id} as '{display_name}' (participant_id={participant_id})",
        flush=True,
    )

    sent = 0
    bearing = 0.0
    revision: int | None = None
    try:
        while count is None or sent < count:
            pos = orbit_position(orbit, bearing_deg=bearing)
            try:
                resp = sync_excursion(
                    base_url=base_url,
                    excursion_id=excursion_id,
                    bearer_token=token,
                    position=pos,
                    is_paused=False,
                    since_revision=revision,
                )
            except urllib.error.HTTPError as err:
                if err.code == 404:
                    print("Excursion ended (404); stopping simulated peer.", flush=True)
                    break
                print(f"Sync HTTP error {err.code}; retrying after interval.", flush=True)
                time.sleep(interval_secs)
                continue
            except urllib.error.URLError as err:
                print(f"Sync network error ({err.reason}); retrying after interval.", flush=True)
                time.sleep(interval_secs)
                continue

            revision = resp.get("revision", revision)
            sent += 1
            if resp.get("unchanged"):
                print(f"[{sent}] Synced (unchanged, rev={revision})", flush=True)
            else:
                n_participants = len(resp.get("participants", []))
                print(
                    f"[{sent}] Synced position (bearing={bearing:.1f}deg, heading={pos['heading_deg']:.1f}deg, rev={revision}, participants={n_participants})",
                    flush=True,
                )
            bearing = (bearing + step_deg) % 360.0
            if count is None or sent < count:
                time.sleep(interval_secs)
    except KeyboardInterrupt:
        print("\nStopping simulated peer.", flush=True)
    return sent


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Join a Lodestar Excursion and sync an orbiting Target Position."
    )
    parser.add_argument("--code", required=True, help="6-char Excursion join code")
    parser.add_argument(
        "--base-url",
        default="http://127.0.0.1:8080",
        help="Backend base URL (default: http://127.0.0.1:8080)",
    )
    parser.add_argument(
        "--name",
        default="Sim Rider",
        help="Participant display name (default: Sim Rider)",
    )
    parser.add_argument(
        "--lat",
        type=float,
        default=37.7749,
        help="Orbit center latitude (default: 37.7749)",
    )
    parser.add_argument(
        "--lng",
        type=float,
        default=-122.4194,
        help="Orbit center longitude (default: -122.4194)",
    )
    parser.add_argument(
        "--radius-m",
        type=float,
        default=250.0,
        help="Orbit radius in meters (default: 250.0)",
    )
    parser.add_argument(
        "--interval",
        type=float,
        default=2.0,
        help="Seconds between sync ticks (default: 2.0)",
    )
    parser.add_argument(
        "--step-deg",
        type=float,
        default=15.0,
        help="Bearing advance in degrees per update (default: 15.0)",
    )
    parser.add_argument(
        "--count",
        type=int,
        default=None,
        help="Optional number of updates to send before exiting (default: infinite)",
    )
    args = parser.parse_args(argv)

    run_simulated_peer(
        base_url=args.base_url,
        join_code=args.code,
        display_name=args.name,
        orbit=OrbitConfig(
            center_lat=args.lat,
            center_lng=args.lng,
            radius_m=args.radius_m,
        ),
        interval_secs=args.interval,
        step_deg=args.step_deg,
        count=args.count,
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
