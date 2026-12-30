import json
import unittest
from unittest.mock import patch
import health
import report


def asset(version, **kwargs):
    return {"name": f"vsco-{version}.apk", "state": "uploaded", **kwargs}


class HealthTests(unittest.TestCase):
    def test_numeric_order_and_supported_baseline(self):
        result = health.select_assets([asset("508"), asset("509"), asset("1000"),
                                       asset("1001", invalid=True),
                                       {"name": "../../vsco-9999.apk", "state": "uploaded"}],
                                      {"508"})
        self.assertEqual([v for v, _ in result], ["508", "1001"])

    def test_dotted_versions(self):
        result = health.select_assets([asset("508.2"), asset("508.10")], {"508.2"})
        self.assertEqual([v for v, _ in result], ["508.2", "508.10"])

    def test_duplicate_blocked(self):
        with self.assertRaises(health.Blocked):
            health.select_assets([asset("508"), asset("508")], {"508"})

    def test_invalid_names_and_states(self):
        with self.assertRaises(health.Blocked):
            health.select_assets([{"name": "vsco-508.apk", "state": "new"},
                                  {"name": "vsco-abc.apk", "state": "uploaded"}], {"508"})

    def test_pin_validation(self):
        self.assertEqual(health.pin("AA:" * 31 + "AA", "test"), "aa" * 32)
        with self.assertRaises(health.Blocked):
            health.pin("missing", "test")

    def test_unknown_status_not_published(self):
        with self.assertRaises(ValueError):
            report.validate(json.dumps([{"version": "508", "supported": True, "status": "arbitrary"}]))

    def test_safe_report(self):
        record = {"version": "508", "supported": True, "status": "patch-failed"}
        self.assertEqual(report.validate(json.dumps([record])), [record])
        with patch.dict("os.environ", {"HEALTH_RESULTS": json.dumps([record]),
                                       "GITHUB_SHA": "a" * 40, "GITHUB_RUN_ID": "123"}):
            with patch.object(report, "gh", side_effect=["[[]]", ""]) as gh:
                report.report()
                payload = json.loads(gh.call_args.kwargs["input_text"])
                self.assertIn("patch-health:vsco:508:patch-failed", payload["body"])

    def test_duplicate_issue_skipped(self):
        record = {"version": "508", "supported": True, "status": "patch-failed"}
        existing = [[{"body": "<!-- patch-health:vsco:508:patch-failed -->"}]]
        with patch.dict("os.environ", {"HEALTH_RESULTS": json.dumps([record]),
                                       "GITHUB_SHA": "a" * 40, "GITHUB_RUN_ID": "123"}):
            with patch.object(report, "gh", return_value=json.dumps(existing)) as gh:
                report.report()
                self.assertEqual(gh.call_count, 1)

    def test_no_issue_for_blocked_or_partial(self):
        records = [{"version": "508", "supported": True, "status": "blocked"},
                   {"version": "509", "supported": False, "status": "patch-only"}]
        with patch.dict("os.environ", {"HEALTH_RESULTS": json.dumps(records),
                                       "GITHUB_SHA": "a" * 40, "GITHUB_RUN_ID": "123"}):
            with patch.object(report, "gh", return_value="[[]]") as gh:
                report.report()
                self.assertEqual(gh.call_count, 1)


if __name__ == "__main__":
    unittest.main()
