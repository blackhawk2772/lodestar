import io
import json
import os
import shutil
import subprocess
import tempfile
import unittest
from unittest import mock
import urllib.error

import sim_peer


class _FakeResponse:
    def __init__(self, payload: dict) -> None:
        self._body = json.dumps(payload).encode("utf-8")

    def read(self) -> bytes:
        return self._body

    def __enter__(self) -> "_FakeResponse":
        return self

    def __exit__(self, *_args: object) -> None:
        return None


class SimPeerTests(unittest.TestCase):
    def test_orbit_position_computes_cardinal_offsets_and_optional_altitude(self):
        cfg = sim_peer.OrbitConfig(
            center_lat=37.7749, center_lng=-122.4194, radius_m=111.195, alt_m=50.0
        )
        north = sim_peer.orbit_position(
            cfg, bearing_deg=0.0, accuracy_m=4.0, recorded_at="2026-12-19T20:00:00Z"
        )
        self.assertNotIn("v", north)
        self.assertNotIn("type", north)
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

    def test_orbit_position_wraps_longitude_across_antimeridian(self):
        cfg = sim_peer.OrbitConfig(
            center_lat=0.0, center_lng=179.999, radius_m=500.0, alt_m=None
        )
        pos = sim_peer.orbit_position(cfg, bearing_deg=90.0)
        self.assertGreaterEqual(pos["lng"], -180.0)
        self.assertLessEqual(pos["lng"], 180.0)
        self.assertLess(pos["lng"], -179.99)

    def test_sync_excursion_posts_expected_url_headers_and_body(self):
        captured = {}

        def fake_urlopen(req, timeout=10):
            captured["url"] = req.full_url
            captured["method"] = req.get_method()
            captured["auth"] = req.get_header("Authorization")
            captured["body"] = json.loads(req.data.decode("utf-8"))
            return _FakeResponse({"v": 1, "revision": 7, "unchanged": False, "participants": []})

        with mock.patch("urllib.request.urlopen", side_effect=fake_urlopen):
            resp = sim_peer.sync_excursion(
                base_url="http://127.0.0.1:8080/",
                excursion_id="exc-1",
                bearer_token="tok-abc",
                position={"lat": 37.77, "lng": -122.42, "recorded_at": "2026-12-21T20:00:00Z"},
                is_paused=False,
                since_revision=6,
            )

        self.assertEqual(resp["revision"], 7)
        self.assertEqual(captured["url"], "http://127.0.0.1:8080/v1/excursions/exc-1/sync")
        self.assertEqual(captured["method"], "POST")
        self.assertEqual(captured["auth"], "Bearer tok-abc")
        self.assertEqual(captured["body"]["v"], 1)
        self.assertEqual(captured["body"]["is_paused"], False)
        self.assertEqual(captured["body"]["since_revision"], 6)
        self.assertEqual(captured["body"]["position"]["lat"], 37.77)

    def test_run_simulated_peer_handles_unchanged_and_exits_cleanly_on_404(self):
        calls = 0

        def fake_sync(**kwargs):
            nonlocal calls
            calls += 1
            if calls == 1:
                return {"v": 1, "revision": 2, "unchanged": False, "participants": [{"participant_id": "p-1"}]}
            if calls == 2:
                return {"v": 1, "revision": 2, "unchanged": True}
            raise urllib.error.HTTPError(
                url="http://127.0.0.1:8080/v1/excursions/exc-1/sync",
                code=404,
                msg="Not Found",
                hdrs=None,  # type: ignore[arg-type]
                fp=io.BytesIO(b'{"error":"excursion not found"}'),
            )

        with (
            mock.patch.object(
                sim_peer,
                "join_excursion",
                return_value={
                    "excursion_id": "exc-1",
                    "participant_id": "p-1",
                    "session_token": "tok-1",
                },
            ),
            mock.patch.object(sim_peer, "sync_excursion", side_effect=fake_sync),
            mock.patch("time.sleep", return_value=None),
        ):
            sent = sim_peer.run_simulated_peer(
                base_url="http://127.0.0.1:8080",
                join_code="K7M9PX",
                display_name="Sim Rider",
                orbit=sim_peer.OrbitConfig(37.7749, -122.4194, 100.0),
                interval_secs=0.0,
                step_deg=15.0,
                count=5,
            )

        self.assertEqual(sent, 2)
        self.assertEqual(calls, 3)


class HelperScriptTests(unittest.TestCase):
    def test_android_device_deploy_targets_serial_and_checks_connect_output(self):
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
            self.assertIn('adb -s "$1" install -r "$5"', logged)
            self.assertIn('adb -s "$1" shell am start -n "$6"', logged)
            self.assertIn("192.168.1.50:5555", logged)

    def test_dev_backend_passes_locked_flag(self):
        script_path = os.path.join(os.path.dirname(__file__), "dev-backend.sh")
        with open(script_path, encoding="utf-8") as fh:
            content = fh.read()
        self.assertIn("cargo run --locked --manifest-path backend/Cargo.toml", content)

    def test_garmin_sim_script_stubs_and_missing_podman(self):
        script_path = os.path.join(os.path.dirname(__file__), "garmin-sim.sh")
        setup = subprocess.run([script_path, "setup"], capture_output=True, text=True, check=False)
        self.assertEqual(setup.returncode, 0)
        self.assertIn("build-image", setup.stdout)
        self.assertIn("sdkmanager", setup.stdout)

        with tempfile.TemporaryDirectory() as tmp:
            os.symlink(shutil.which("dirname"), os.path.join(tmp, "dirname"))
            env_empty = os.environ.copy()
            env_empty["PATH"] = tmp
            missing = subprocess.run(
                [shutil.which("bash") or "/bin/bash", script_path, "build"],
                env=env_empty,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertNotEqual(missing.returncode, 0)
            self.assertIn("podman not found", missing.stderr)

            log_file = os.path.join(tmp, "podman.log")
            fake_podman = os.path.join(tmp, "podman")
            with open(fake_podman, "w", encoding="utf-8") as fh:
                fh.write(f'#!/usr/bin/env bash\necho "$@" >> "{log_file}"\n')
            os.chmod(fake_podman, 0o755)

            dummy_zip = os.path.join(tmp, "connectiq-sdk-manager-linux.zip")
            with open(dummy_zip, "wb") as fh:
                fh.write(b"dummy")

            env = os.environ.copy()
            env["PATH"] = tmp + os.pathsep + env.get("PATH", "")

            for args in (["build-image", dummy_zip], ["sdkmanager"], ["keygen"], ["build"], ["test"]):
                res = subprocess.run(
                    [script_path] + args, env=env, capture_output=True, text=True, check=False
                )
                self.assertEqual(res.returncode, 0, res.stderr)

            with open(log_file, encoding="utf-8") as fh:
                logged = fh.read()
            self.assertIn("SDKMANAGER_ZIP=connectiq-sdk-manager-linux.zip", logged)
            self.assertIn("--userns=keep-id", logged)
            self.assertIn("--security-opt label=disable", logged)
            self.assertIn("sdkmanager", logged)
            self.assertIn("openssl pkcs8", logged)
            self.assertIn("--unit-test -w", logged)
            self.assertIn("monkeydo", logged)
            self.assertIn(" -t", logged)

    def test_zepp_sim_script_stubs_pinned_version_and_missing_podman(self):
        script_path = os.path.join(os.path.dirname(__file__), "zepp-sim.sh")
        setup = subprocess.run([script_path, "setup"], capture_output=True, text=True, check=False)
        self.assertEqual(setup.returncode, 0)
        self.assertIn("@zeppos/zeus-cli@1.10.3", setup.stdout)
        self.assertIn("build-image", setup.stdout)

        with tempfile.TemporaryDirectory() as tmp:
            os.symlink(shutil.which("dirname"), os.path.join(tmp, "dirname"))
            env_empty = os.environ.copy()
            env_empty["PATH"] = tmp
            missing = subprocess.run(
                [shutil.which("bash") or "/bin/bash", script_path, "build"],
                env=env_empty,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertNotEqual(missing.returncode, 0)
            self.assertIn("podman not found", missing.stderr)

            log_file = os.path.join(tmp, "podman.log")
            fake_podman = os.path.join(tmp, "podman")
            with open(fake_podman, "w", encoding="utf-8") as fh:
                fh.write(f'#!/usr/bin/env bash\necho "$@" >> "{log_file}"\n')
            os.chmod(fake_podman, 0o755)

            dummy_deb = os.path.join(tmp, "simulator_2.1.3_linux_amd64.deb")
            with open(dummy_deb, "wb") as fh:
                fh.write(b"dummy")

            env = os.environ.copy()
            env["PATH"] = tmp + os.pathsep + env.get("PATH", "")

            for args in (["build-image", dummy_deb], ["build"], ["sim"]):
                res = subprocess.run(
                    [script_path] + args, env=env, capture_output=True, text=True, check=False
                )
                self.assertEqual(res.returncode, 0, res.stderr)

            with open(log_file, encoding="utf-8") as fh:
                logged = fh.read()
            self.assertIn("SIMULATOR_DEB=simulator_2.1.3_linux_amd64.deb", logged)
            self.assertIn("--userns=keep-id", logged)
            self.assertIn("--security-opt label=disable", logged)
            self.assertIn("--network host", logged)
            self.assertIn("--no-sandbox", logged)
            self.assertIn("zeus build", logged)


if __name__ == "__main__":
    unittest.main()
