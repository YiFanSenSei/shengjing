"""No network or real provider credentials required."""
import json
import unittest
from unittest.mock import patch

from evaluation import planner_bench as bench, planner_env


class PlannerBenchTest(unittest.TestCase):
    def request(self, body):
        raw = json.dumps(dict(text=bench.FOLLOW, active=[], scene="DOOR")).encode()
        with patch.object(bench, "HTTPConnection") as connection:
            client = connection.return_value
            response = client.getresponse.return_value.__enter__.return_value
            response.status = 200
            response.read.return_value = json.dumps(body).encode()
            try:
                return bench.live_request(8787, "test-pairing", raw)
            finally:
                connection.assert_called_once_with(bench.server.HOST, 8787, timeout=12)
                client.close.assert_called_once()

    def test_live_reply_preserves_source_and_still_checks_goals(self):
        for provider in ("whu", "deepseek"):
            with self.subTest(provider=provider):
                item = dict(goal="VISIT", minutes=0, mode="AUTO")
                plan = dict(source=provider, status="PLAN", items=[item])
                self.assertEqual(self.request(plan), (200, plan))
                item["goal"] = "FAMILY"  # A door sound alone cannot identify a visitor.
                self.assertEqual(self.request(plan), (503, {}))

    def test_simulated_unknown_and_missing_sources_cannot_pass_as_live(self):
        for source in ("mock", "other", ["whu"]):
            with self.subTest(source=source), self.assertRaises(SystemExit):
                self.request(dict(source=source, status="CLARIFY", items=[]))
        self.assertEqual(self.request({}), (503, {}))
        self.assertEqual(self.request([]), (503, {}))

    def test_java_keeps_build_settings_without_inheriting_provider_secrets(self):
        build = {"JAVA_HOME": "test-jdk", "ANDROID_HOME": "test-sdk"}
        secrets = ("WHU_API_KEY", "DEEPSEEK_API_KEY", "SHENGJING_RELAY_TOKEN",
                   "CREDENTIALS_DIRECTORY", "other_api_key", "other_api_token")
        env = {**build, **dict.fromkeys(secrets, "unused")}
        with patch.object(planner_env.os, "environ", env):
            self.assertEqual(planner_env.java_env(), build)
