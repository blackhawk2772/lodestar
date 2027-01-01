import base64
import json
import unittest

import export_daily_metrics as mod


class ExportDailyMetricsTest(unittest.TestCase):
    def test_build_daily_row_computes_aggregates_and_formats_countries(self) -> None:
        responses = {
            "sum(increase(lodestar_excursions_created_total[24h]))": [
                {"value": [1700000000, "12.2"]}
            ],
            'sum(increase(lodestar_participants_joined_total{role="host"}[24h]))': [
                {"value": [1700000000, "12"]}
            ],
            'sum(increase(lodestar_participants_joined_total{role="guest"}[24h]))': [
                {"value": [1700000000, "29"]}
            ],
            'sum(increase(lodestar_excursions_completed_total{reason="host_ended"}[24h]))': [
                {"value": [1700000000, "5"]}
            ],
            'sum(increase(lodestar_excursions_completed_total{reason="all_left"}[24h]))': [
                {"value": [1700000000, "4"]}
            ],
            'sum(increase(lodestar_excursions_completed_total{reason="expired"}[24h]))': [
                {"value": [1700000000, "2"]}
            ],
            'sum(increase(lodestar_excursion_peak_participants_bucket{le="1"}[24h]))': [
                {"value": [1700000000, "3"]}
            ],
            "sum(increase(lodestar_excursion_peak_participants_count[24h]))": [
                {"value": [1700000000, "11"]}
            ],
            "histogram_quantile(0.5, sum by (le) (increase(lodestar_excursion_duration_seconds_bucket[24h])))": [
                {"value": [1700000000, "2730"]}
            ],
            "max_over_time(lodestar_active_excursions[24h])": [
                {"value": [1700000000, "4"]}
            ],
            "max_over_time(lodestar_active_participants[24h])": [
                {"value": [1700000000, "14"]}
            ],
            "sum(increase(lodestar_positions_received_total[24h]))": [
                {"value": [1700000000, "1850"]}
            ],
            'sum(increase(lodestar_sync_responses_total{outcome="snapshot"}[24h]))': [
                {"value": [1700000000, "250"]}
            ],
            'sum(increase(lodestar_sync_responses_total{outcome="unchanged"}[24h]))': [
                {"value": [1700000000, "750"]}
            ],
            "topk(5, sum by (country) (increase(lodestar_requests_by_country_total[24h])))": [
                {"metric": {"country": "DE"}, "value": [1700000000, "115.4"]},
                {"metric": {"country": "ES"}, "value": [1700000000, "420.1"]},
                {"metric": {"country": "FR"}, "value": [1700000000, "0"]},
            ],
        }
        row = mod.build_daily_row("2026-12-31", lambda q: responses.get(q, []))
        self.assertEqual(len(row), len(mod.DAILY_HEADERS))
        self.assertEqual(
            row,
            [
                "2026-12-31",
                12,
                12,
                29,
                41,
                5,
                4,
                2,
                3,
                8,
                45.5,
                4,
                14,
                1850,
                75.0,
                "ES:420, DE:115",
            ],
        )

    def test_build_daily_row_handles_empty_and_nan_prometheus_results(self) -> None:
        responses = {
            "histogram_quantile(0.5, sum by (le) (increase(lodestar_excursion_duration_seconds_bucket[24h])))": [
                {"value": [1700000000, "NaN"]}
            ],
            'sum(increase(lodestar_excursion_peak_participants_bucket{le="1"}[24h]))': [
                {"value": [1700000000, "2"]}
            ],
            "sum(increase(lodestar_excursion_peak_participants_count[24h]))": [
                {"value": [1700000000, "1"]}
            ],
        }
        row = mod.build_daily_row("2027-01-01", lambda q: responses.get(q, []))
        mapped = dict(zip(mod.DAILY_HEADERS, row))
        self.assertEqual(mapped["median_duration_min"], 0)
        self.assertEqual(mapped["group_excursions"], 0)
        self.assertEqual(mapped["sync_unchanged_pct"], 0.0)
        self.assertEqual(mapped["top_countries"], "")

    def test_append_daily_row_is_idempotent_by_date(self) -> None:
        appended: list[list[object]] = []
        skipped = mod.append_daily_row_idempotent(
            date_utc="2026-12-31",
            row=["2026-12-31", 1],
            fetch_dates_fn=lambda: {"date_utc", "2026-12-30", "2026-12-31"},
            append_fn=appended.append,
        )
        self.assertFalse(skipped)
        self.assertEqual(appended, [])

        did_append = mod.append_daily_row_idempotent(
            date_utc="2027-01-01",
            row=["2027-01-01", 2],
            fetch_dates_fn=lambda: {"date_utc", "2026-12-31"},
            append_fn=appended.append,
        )
        self.assertTrue(did_append)
        self.assertEqual(appended, [["2027-01-01", 2]])

    def test_build_jwt_assertion_encodes_rs256_claims_without_padding(self) -> None:
        captured: dict[str, bytes] = {}

        def fake_signer(payload: bytes, key: str) -> bytes:
            captured["payload"] = payload
            captured["key"] = key.encode("utf-8")
            return b"sig-bytes"

        token = mod.build_jwt_assertion(
            service_account={
                "client_email": "metrics@lodestar.iam.gserviceaccount.com",
                "private_key": "FAKE-KEY",
            },
            signer=fake_signer,
            now_epoch=1_700_000_000,
        )
        parts = token.split(".")
        self.assertEqual(len(parts), 3)
        self.assertTrue(all("=" not in p for p in parts))

        def decode_part(part: str) -> dict[str, object]:
            padded = part + "=" * ((4 - len(part) % 4) % 4)
            return json.loads(base64.urlsafe_b64decode(padded).decode("utf-8"))

        header = decode_part(parts[0])
        claims = decode_part(parts[1])
        self.assertEqual(header, {"alg": "RS256", "typ": "JWT"})
        self.assertEqual(claims["iss"], "metrics@lodestar.iam.gserviceaccount.com")
        self.assertEqual(claims["scope"], mod.SHEETS_SCOPE)
        self.assertEqual(claims["aud"], mod.TOKEN_URL)
        self.assertEqual(claims["iat"], 1_700_000_000)
        self.assertEqual(claims["exp"], 1_700_003_600)
        self.assertEqual(captured["key"], b"FAKE-KEY")
        self.assertEqual(captured["payload"], f"{parts[0]}.{parts[1]}".encode("ascii"))

    def test_build_fly_auth_header_preserves_flyv1_and_bearer_prefixes(self) -> None:
        self.assertEqual(
            mod.build_fly_auth_header("FlyV1 fm2_abc123"),
            "FlyV1 fm2_abc123",
        )
        self.assertEqual(
            mod.build_fly_auth_header("  Bearer fo1_xyz789  "),
            "Bearer fo1_xyz789",
        )
        self.assertEqual(
            mod.build_fly_auth_header("fm2_rawtoken"),
            "Bearer fm2_rawtoken",
        )

    def test_format_step_summary_renders_status_and_kpis_without_secrets(self) -> None:
        row = [
            "2026-12-31",
            12,
            12,
            29,
            41,
            5,
            4,
            2,
            3,
            8,
            45.5,
            4,
            14,
            1850,
            75.0,
            "ES:420, DE:115",
        ]
        summary_appended = mod.format_step_summary("2026-12-31", row, appended=True)
        self.assertIn("### Lodestar Daily Metrics — 2026-12-31", summary_appended)
        self.assertIn("| Status | Appended |", summary_appended)
        self.assertIn("| Excursions Created | 12 |", summary_appended)
        self.assertIn("| Total Participants | 41 |", summary_appended)
        self.assertIn("| Sync Unchanged % | 75.0% |", summary_appended)

        summary_skipped = mod.format_step_summary("2026-12-31", row, appended=False)
        self.assertIn("| Status | Skipped (already recorded) |", summary_skipped)


if __name__ == "__main__":
    unittest.main()
