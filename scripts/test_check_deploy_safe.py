import unittest

import check_deploy_safe as mod


class CheckDeploySafeTest(unittest.TestCase):
    def test_should_deploy_for_paths_matches_backend_and_deploy_only(self) -> None:
        self.assertTrue(mod.should_deploy_for_paths(["backend/src/http.rs"]))
        self.assertTrue(mod.should_deploy_for_paths(["backend/web/app.js"]))
        self.assertTrue(mod.should_deploy_for_paths(["deploy/fly.toml"]))
        self.assertTrue(mod.should_deploy_for_paths(["docs/VISION.md", "backend/Cargo.toml"]))

        self.assertFalse(mod.should_deploy_for_paths([]))
        self.assertFalse(mod.should_deploy_for_paths(["android/app/src/main/AndroidManifest.xml"]))
        self.assertFalse(mod.should_deploy_for_paths(["zepp/app.json", "garmin/source/App.mc"]))
        self.assertFalse(mod.should_deploy_for_paths(["docs/assets/lodestar-icon-240.png", "README.md"]))
        self.assertFalse(mod.should_deploy_for_paths([".github/workflows/ci.yml", "scripts/export_daily_metrics.py"]))

    def test_evaluate_deploy_gate_handles_paths_active_excursions_and_force(self) -> None:
        # Non-backend push is skipped
        ok, reason = mod.evaluate_deploy_gate(
            changed_paths=["docs/VISION.md"],
            event_name="push",
            force_deploy=False,
            active_excursions=0,
        )
        self.assertFalse(ok)
        self.assertIn("No backend/ or deploy/ files changed", reason)

        # Backend push with 0 active deploys
        ok, _ = mod.evaluate_deploy_gate(
            changed_paths=["backend/src/web.rs"],
            event_name="push",
            force_deploy=False,
            active_excursions=0,
        )
        self.assertTrue(ok)

        # Backend push with active Excursions is skipped
        ok, reason = mod.evaluate_deploy_gate(
            changed_paths=["backend/src/web.rs"],
            event_name="push",
            force_deploy=False,
            active_excursions=2,
        )
        self.assertFalse(ok)
        self.assertIn("2 active Excursion(s)", reason)

        # Manual dispatch respects active Excursions when force=False
        ok, _ = mod.evaluate_deploy_gate(
            changed_paths=[],
            event_name="workflow_dispatch",
            force_deploy=False,
            active_excursions=2,
        )
        self.assertFalse(ok)

        # Manual dispatch overrides when force=True
        ok, _ = mod.evaluate_deploy_gate(
            changed_paths=[],
            event_name="workflow_dispatch",
            force_deploy=True,
            active_excursions=2,
        )
        self.assertTrue(ok)

        # Unknown active count (e.g., metrics token not configured) does not deadlock deploy
        ok, _ = mod.evaluate_deploy_gate(
            changed_paths=["deploy/Containerfile"],
            event_name="push",
            force_deploy=False,
            active_excursions=None,
        )
        self.assertTrue(ok)

    def test_fetch_active_excursions_returns_none_on_missing_or_error(self) -> None:
        self.assertIsNone(mod.fetch_active_excursions("", "tok"))
        self.assertIsNone(mod.fetch_active_excursions("personal", ""))

        def boom(*_args):
            raise RuntimeError("HTTP 403")

        self.assertIsNone(mod.fetch_active_excursions("personal", "tok", query_fn=boom))

        def ok_query(*_args):
            return [{"value": [1700000000, "3.0"]}]

        self.assertEqual(mod.fetch_active_excursions("personal", "tok", query_fn=ok_query), 3)


if __name__ == "__main__":
    unittest.main()
