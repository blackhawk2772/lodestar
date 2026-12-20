#!/usr/bin/env python3
"""Zero-dependency simulated peer Target for Lodestar.

Joins an active Excursion by 6-character Crockford Base32 join code and streams
a moving Target Position over an authenticated WebSocket so the compass ring,
bezel pips, and focus-lock arrow can be exercised live with a single device.
"""

from __future__ import annotations

import argparse
import base64
from dataclasses import dataclass
from datetime import datetime, timezone
import hashlib
import json
import math
import os
import socket
import ssl
import struct
import sys
import time
from typing import Any
from urllib.parse import urlparse
import urllib.request

EARTH_RADIUS_M = 6_371_000.0
WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"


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
    """Compute a v1 PositionUpdate payload orbiting the configured center."""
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
        "v": 1,
        "type": "position_update",
        "lat": round(math.degrees(lat2), 6),
        "lng": round(lng_deg, 6),
        "heading_deg": round((bearing_deg + 90.0) % 360.0, 2),
        "accuracy_m": accuracy_m,
        "recorded_at": ts,
    }
    if orbit.alt_m is not None:
        payload["alt_m"] = round(orbit.alt_m, 2)
    return payload


def encode_ws_frame(opcode: int, payload: bytes) -> bytes:
    """Encode a single FIN=1, masked RFC 6455 client-to-server WebSocket frame."""
    header = bytearray()
    header.append(0x80 | (opcode & 0x0F))
    length = len(payload)
    if length < 126:
        header.append(0x80 | length)
    elif length < 65536:
        header.append(0x80 | 126)
        header.extend(struct.pack("!H", length))
    else:
        header.append(0x80 | 127)
        header.extend(struct.pack("!Q", length))

    mask = os.urandom(4)
    header.extend(mask)
    masked = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
    return bytes(header) + masked


def _dial_socket(ws_url: str, timeout: float) -> socket.socket:
    parsed = urlparse(ws_url)
    use_tls = parsed.scheme == "wss"
    host = parsed.hostname or "127.0.0.1"
    port = parsed.port or (443 if use_tls else 80)
    raw_sock = socket.create_connection((host, port), timeout=timeout)
    if use_tls:
        ctx = ssl.create_default_context()
        return ctx.wrap_socket(raw_sock, server_hostname=host)
    return raw_sock


class WsClient:
    """Minimal RFC 6455 WebSocket client using only the Python standard library."""

    def __init__(
        self,
        ws_url: str,
        bearer_token: str,
        timeout: float = 10.0,
        sock: Any | None = None,
    ) -> None:
        parsed = urlparse(ws_url)
        host = parsed.hostname or "127.0.0.1"
        path = parsed.path or "/"
        if parsed.query:
            path = f"{path}?{parsed.query}"

        self._timeout = timeout
        self._sock: Any = sock if sock is not None else _dial_socket(ws_url, timeout)

        key = base64.b64encode(os.urandom(16)).decode("ascii")
        expected_accept = base64.b64encode(
            hashlib.sha1((key + WS_GUID).encode("ascii")).digest()
        ).decode("ascii")

        host_header = f"{host}:{parsed.port}" if parsed.port else host
        request = (
            f"GET {path} HTTP/1.1\r\n"
            f"Host: {host_header}\r\n"
            f"Upgrade: websocket\r\n"
            f"Connection: Upgrade\r\n"
            f"Sec-WebSocket-Key: {key}\r\n"
            f"Sec-WebSocket-Version: 13\r\n"
            f"Authorization: Bearer {bearer_token}\r\n"
            f"\r\n"
        )
        self._sock.sendall(request.encode("ascii"))

        response_buf = bytearray()
        while b"\r\n\r\n" not in response_buf:
            chunk = self._sock.recv(4096)
            if not chunk:
                raise ConnectionError("Connection closed during WebSocket handshake")
            response_buf.extend(chunk)

        header_bytes, leftover = bytes(response_buf).split(b"\r\n\r\n", 1)
        self._leftover = bytearray(leftover)
        header_lines = header_bytes.decode("iso-8859-1").split("\r\n")
        if "101" not in header_lines[0]:
            raise ConnectionError(f"WebSocket handshake failed: {header_lines[0]}")

        headers = {}
        for line in header_lines[1:]:
            if ":" in line:
                k, v = line.split(":", 1)
                headers[k.strip().lower()] = v.strip()
        if headers.get("sec-websocket-accept") != expected_accept:
            raise ConnectionError("Invalid Sec-WebSocket-Accept header")

    def _try_pop_frame(self) -> tuple[int, bytes] | None:
        buf = self._leftover
        if len(buf) < 2:
            return None
        b1, b2 = buf[0], buf[1]
        opcode = b1 & 0x0F
        masked = bool(b2 & 0x80)
        length = b2 & 0x7F
        offset = 2
        if length == 126:
            if len(buf) < offset + 2:
                return None
            length = struct.unpack("!H", buf[offset : offset + 2])[0]
            offset += 2
        elif length == 127:
            if len(buf) < offset + 8:
                return None
            length = struct.unpack("!Q", buf[offset : offset + 8])[0]
            offset += 8
        mask_len = 4 if masked else 0
        frame_end = offset + mask_len + length
        if len(buf) < frame_end:
            return None
        mask = bytes(buf[offset : offset + 4]) if masked else None
        payload = bytes(buf[offset + mask_len : frame_end])
        del buf[:frame_end]
        if mask is not None:
            payload = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
        return opcode, payload

    def send_json(self, obj: dict[str, Any]) -> None:
        data = json.dumps(obj).encode("utf-8")
        self._sock.sendall(encode_ws_frame(0x1, data))

    def recv_json(self) -> dict[str, Any] | None:
        while True:
            frame = self._try_pop_frame()
            if frame is None:
                chunk = self._sock.recv(4096)
                if not chunk:
                    raise ConnectionError("WebSocket connection closed unexpectedly")
                self._leftover.extend(chunk)
                continue
            opcode, payload = frame
            if opcode == 0x1:  # text
                return json.loads(payload.decode("utf-8"))
            if opcode == 0x9:  # ping -> pong
                self._sock.sendall(encode_ws_frame(0xA, payload))
            elif opcode == 0x8:  # close
                return None

    def drain_inbound(self) -> tuple[list[dict[str, Any]], bool]:
        """Drain all currently buffered inbound frames without blocking.

        Buffers partial frames without desynchronizing, automatically answers Ping
        frames with Pong, and returns `(events, closed)`.
        """
        events: list[dict[str, Any]] = []
        closed = False
        prev_timeout = self._sock.gettimeout()
        self._sock.settimeout(0.0)
        try:
            while True:
                try:
                    chunk = self._sock.recv(4096)
                except (BlockingIOError, TimeoutError, ssl.SSLWantReadError):
                    break
                if not chunk:
                    closed = True
                    break
                self._leftover.extend(chunk)
        finally:
            self._sock.settimeout(prev_timeout)

        while True:
            frame = self._try_pop_frame()
            if frame is None:
                break
            opcode, payload = frame
            if opcode == 0x1:
                events.append(json.loads(payload.decode("utf-8")))
            elif opcode == 0x9:
                self._sock.sendall(encode_ws_frame(0xA, payload))
            elif opcode == 0x8:
                closed = True
                break

        return events, closed

    def close(self) -> None:
        try:
            self._sock.sendall(encode_ws_frame(0x8, b""))
        except OSError:
            pass
        finally:
            self._sock.close()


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


def http_to_ws_url(base_url: str, excursion_id: str) -> str:
    trimmed = base_url.rstrip("/")
    if trimmed.startswith("https://"):
        ws_base = "wss://" + trimmed[len("https://") :]
    elif trimmed.startswith("http://"):
        ws_base = "ws://" + trimmed[len("http://") :]
    else:
        ws_base = trimmed
    return f"{ws_base}/v1/excursions/{excursion_id}/ws"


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

    ws_url = http_to_ws_url(base_url, excursion_id)
    ws = WsClient(ws_url, token)
    sent = 0
    try:
        snapshot = ws.recv_json()
        if snapshot:
            n_participants = len(snapshot.get("participants", []))
            print(
                f"Connected WebSocket; received {snapshot.get('type')} ({n_participants} participant(s))",
                flush=True,
            )

        bearing = 0.0
        while count is None or sent < count:
            inbound, closed = ws.drain_inbound()
            for ev in inbound:
                if ev.get("type") == "error":
                    print(
                        f"Server error: {ev.get('code')} ({ev.get('message')})",
                        flush=True,
                    )
            if closed:
                print("WebSocket closed by server; stopping simulated peer.", flush=True)
                break

            update = orbit_position(orbit, bearing_deg=bearing)
            ws.send_json(update)
            sent += 1
            print(
                f"[{sent}] Sent position_update (bearing={bearing:.1f}deg, heading={update['heading_deg']:.1f}deg)",
                flush=True,
            )
            bearing = (bearing + step_deg) % 360.0
            if count is None or sent < count:
                time.sleep(interval_secs)
    except KeyboardInterrupt:
        print("\nStopping simulated peer.", flush=True)
    finally:
        ws.close()
    return sent


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Join a Lodestar Excursion and stream an orbiting Target Position."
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
        help="Seconds between Position updates (default: 2.0)",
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
