import base64
import hashlib
import json
import struct
import unittest

import sim_peer


def _server_frame(opcode: int, payload: bytes) -> bytes:
    header = bytearray([0x80 | (opcode & 0x0F)])
    n = len(payload)
    if n < 126:
        header.append(n)
    elif n < 65536:
        header.append(126)
        header.extend(struct.pack("!H", n))
    else:
        header.append(127)
        header.extend(struct.pack("!Q", n))
    return bytes(header) + payload


class FakeSocket:
    """In-memory socket adapter for testing WsClient without network I/O."""

    def __init__(self, accept_override: str | None = None, status_line: str = "HTTP/1.1 101 Switching Protocols"):
        self.sent = bytearray()
        self._incoming = bytearray()
        self._handshake_done = False
        self._accept_override = accept_override
        self._status_line = status_line
        self._post_handshake_frames = bytearray()
        self.closed = False
        self.timeout: float | None = None

    def queue_server_frame(self, opcode: int, payload: bytes) -> None:
        self._post_handshake_frames.extend(_server_frame(opcode, payload))

    def settimeout(self, value: float | None) -> None:
        self.timeout = value

    def gettimeout(self) -> float | None:
        return self.timeout

    def sendall(self, data: bytes) -> None:
        self.sent.extend(data)
        if not self._handshake_done and b"\r\n\r\n" in self.sent:
            self._handshake_done = True
            headers_text = self.sent.split(b"\r\n\r\n", 1)[0].decode("ascii")
            ws_key = ""
            for line in headers_text.split("\r\n"):
                if line.lower().startswith("sec-websocket-key:"):
                    ws_key = line.split(":", 1)[1].strip()
            accept = self._accept_override or base64.b64encode(
                hashlib.sha1((ws_key + sim_peer.WS_GUID).encode("ascii")).digest()
            ).decode("ascii")
            resp = (
                f"{self._status_line}\r\n"
                f"Upgrade: websocket\r\n"
                f"Connection: Upgrade\r\n"
                f"Sec-WebSocket-Accept: {accept}\r\n\r\n"
            ).encode("ascii")
            self._incoming.extend(resp)
            # Deliver queued frames immediately with handshake to exercise leftover buffering
            self._incoming.extend(self._post_handshake_frames)
            self._post_handshake_frames.clear()

    def recv(self, n: int) -> bytes:
        if not self._incoming:
            if self.timeout == 0.0:
                raise BlockingIOError()
            return b""
        chunk = bytes(self._incoming[:n])
        del self._incoming[:n]
        return chunk

    def close(self) -> None:
        self.closed = True


class SimPeerTests(unittest.TestCase):
    def test_orbit_position_computes_cardinal_offsets_and_optional_altitude(self):
        cfg = sim_peer.OrbitConfig(
            center_lat=37.7749, center_lng=-122.4194, radius_m=111.195, alt_m=50.0
        )
        north = sim_peer.orbit_position(
            cfg, bearing_deg=0.0, accuracy_m=4.0, recorded_at="2026-12-19T20:00:00Z"
        )
        self.assertEqual(north["v"], 1)
        self.assertEqual(north["type"], "position_update")
        self.assertAlmostEqual(north["lat"], 37.7759, places=4)
        self.assertAlmostEqual(north["lng"], -122.4194, places=4)
        self.assertEqual(north["alt_m"], 50.0)
        self.assertAlmostEqual(north["heading_deg"], 90.0, places=3)

        no_alt_cfg = sim_peer.OrbitConfig(
            center_lat=37.7749, center_lng=-122.4194, radius_m=111.195, alt_m=None
        )
        south = sim_peer.orbit_position(no_alt_cfg, bearing_deg=180.0)
        self.assertAlmostEqual(south["lat"], 37.7739, places=4)
        self.assertAlmostEqual(south["heading_deg"], 270.0, places=3)
        self.assertNotIn("alt_m", south)

    def test_ws_frame_encoding_masks_short_and_extended_16bit_frames(self):
        for payload_text in [json.dumps({"v": 1, "type": "position_update"}), "x" * 300]:
            frame = sim_peer.encode_ws_frame(opcode=0x1, payload=payload_text.encode("utf-8"))
            self.assertEqual(frame[0], 0x81)
            self.assertTrue(frame[1] & 0x80)
            length = frame[1] & 0x7F
            offset = 2
            if length == 126:
                length = struct.unpack("!H", frame[2:4])[0]
                offset = 4
            mask = frame[offset : offset + 4]
            masked = frame[offset + 4 : offset + 4 + length]
            unmasked = bytes(b ^ mask[i % 4] for i, b in enumerate(masked))
            self.assertEqual(unmasked.decode("utf-8"), payload_text)

    def test_http_to_ws_url_handles_schemes_and_trailing_slashes(self):
        self.assertEqual(
            sim_peer.http_to_ws_url("http://127.0.0.1:8080/", "abc"),
            "ws://127.0.0.1:8080/v1/excursions/abc/ws",
        )
        self.assertEqual(
            sim_peer.http_to_ws_url("https://api.lodestar.example///", "abc"),
            "wss://api.lodestar.example/v1/excursions/abc/ws",
        )

    def test_ws_client_validates_handshake_and_handles_ping_pong_and_drain(self):
        sock = FakeSocket()
        sock.queue_server_frame(0x1, json.dumps({"type": "snapshot", "participants": []}).encode())
        sock.queue_server_frame(0x9, b"hb")  # Ping -> must trigger Pong
        sock.queue_server_frame(0x1, json.dumps({"type": "error", "code": "rate_limited"}).encode())

        ws = sim_peer.WsClient("ws://127.0.0.1:8080/v1/excursions/x/ws", "tok", sock=sock)
        snap = ws.recv_json()
        self.assertEqual(snap["type"], "snapshot")

        # Drain inbound frames non-blockingly: answers Ping with Pong and returns error event
        drained, closed = ws.drain_inbound()
        self.assertFalse(closed)
        self.assertEqual(len(drained), 1)
        self.assertEqual(drained[0]["code"], "rate_limited")
        # Verify Pong frame (0x8A) was sent in response to Ping
        self.assertIn(bytes([0x8A]), bytes(sock.sent))

    def test_ws_client_rejects_bad_status_and_bad_accept(self):
        bad_status = FakeSocket(status_line="HTTP/1.1 401 Unauthorized")
        with self.assertRaises(ConnectionError):
            sim_peer.WsClient("ws://127.0.0.1:8080/v1/excursions/x/ws", "tok", sock=bad_status)

        bad_accept = FakeSocket(accept_override="wrong-accept-value==")
        with self.assertRaises(ConnectionError):
            sim_peer.WsClient("ws://127.0.0.1:8080/v1/excursions/x/ws", "tok", sock=bad_accept)

    def test_orbit_position_wraps_longitude_across_antimeridian(self):
        cfg = sim_peer.OrbitConfig(
            center_lat=0.0, center_lng=179.999, radius_m=500.0, alt_m=None
        )
        pos = sim_peer.orbit_position(cfg, bearing_deg=90.0)
        self.assertGreaterEqual(pos["lng"], -180.0)
        self.assertLessEqual(pos["lng"], 180.0)
        self.assertLess(pos["lng"], -179.99)

    def test_drain_inbound_handles_split_nonblocking_frame_without_desync(self):
        sock = FakeSocket()
        sock.queue_server_frame(0x1, json.dumps({"type": "snapshot", "participants": []}).encode())
        ws = sim_peer.WsClient("ws://127.0.0.1:8080/v1/excursions/x/ws", "tok", sock=sock)
        self.assertEqual(ws.recv_json()["type"], "snapshot")

        # Deliver only the first 2 header bytes of a 16-bit extended frame, then block
        large_msg = json.dumps({"type": "position_broadcast", "pad": "a" * 200}).encode()
        full_frame = _server_frame(0x1, large_msg)
        sock._incoming.extend(full_frame[:2])

        events, closed = ws.drain_inbound()
        self.assertFalse(closed)
        self.assertEqual(events, [])

        # Deliver the remaining bytes of the frame on the next tick
        sock._incoming.extend(full_frame[2:])
        events, closed = ws.drain_inbound()
        self.assertFalse(closed)
        self.assertEqual(len(events), 1)
        self.assertEqual(events[0]["type"], "position_broadcast")
        self.assertEqual(len(events[0]["pad"]), 200)

    def test_drain_inbound_handles_server_close_and_eof(self):
        sock = FakeSocket()
        sock.queue_server_frame(0x1, json.dumps({"type": "snapshot", "participants": []}).encode())
        sock.queue_server_frame(0x8, b"")
        ws = sim_peer.WsClient("ws://127.0.0.1:8080/v1/excursions/x/ws", "tok", sock=sock)
        self.assertEqual(ws.recv_json()["type"], "snapshot")

        events, closed = ws.drain_inbound()
        self.assertTrue(closed)
        self.assertEqual(events, [])

        # Unexpected EOF (empty recv with timeout=0 overridden to return b"")
        eof_sock = FakeSocket()
        eof_sock.queue_server_frame(0x1, json.dumps({"type": "snapshot", "participants": []}).encode())
        ws_eof = sim_peer.WsClient("ws://127.0.0.1:8080/v1/excursions/x/ws", "tok", sock=eof_sock)
        self.assertEqual(ws_eof.recv_json()["type"], "snapshot")
        eof_sock.recv = lambda _n: b""  # type: ignore[method-assign]
        events, closed = ws_eof.drain_inbound()
        self.assertTrue(closed)
        self.assertEqual(events, [])


class HelperScriptTests(unittest.TestCase):
    def test_android_device_deploy_targets_serial_and_checks_connect_output(self):
        import os
        import subprocess
        import tempfile

        script_path = os.path.join(os.path.dirname(__file__), "android-device.sh")
        with tempfile.TemporaryDirectory() as tmp:
            log_file = os.path.join(tmp, "podman.log")
            fake_podman = os.path.join(tmp, "podman")
            with open(fake_podman, "w", encoding="utf-8") as fh:
                fh.write(
                    "#!/usr/bin/env bash\n"
                    f'echo "$@" >> "{log_file}"\n'
                    'if [[ "$1" == "container" && "$2" == "exists" ]]; then exit 0; fi\n'
                    "exit 0\n"
                )
            os.chmod(fake_podman, 0o755)
            env = os.environ.copy()
            env["PATH"] = tmp + os.pathsep + env.get("PATH", "")

            proc = subprocess.run(
                [script_path, "deploy", "192.168.1.50:5555"],
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(proc.returncode, 0, proc.stderr)
            with open(log_file, encoding="utf-8") as fh:
                logged = fh.read()
            self.assertIn('adb -s "$1" reverse', logged)
            self.assertIn('adb -s "$1" install -r "$4"', logged)
            self.assertIn('adb -s "$1" shell am start -n "$5"', logged)
            self.assertIn("192.168.1.50:5555", logged)

    def test_dev_backend_passes_locked_flag(self):
        import os

        script_path = os.path.join(os.path.dirname(__file__), "dev-backend.sh")
        with open(script_path, encoding="utf-8") as fh:
            content = fh.read()
        self.assertIn("cargo run --locked --manifest-path backend/Cargo.toml", content)


if __name__ == "__main__":
    unittest.main()
