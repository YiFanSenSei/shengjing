"""Use a real short-lived TLS relay for the Android app's JVM tests, with synthetic replies only."""
import os
from pathlib import Path
import subprocess
import tempfile

from relay.phone import Sessions, configure_java
from relay.phone_tls import PhoneService


def main():
    configure_java()
    root = Path(__file__).resolve().parents[1]
    gradle = root / "tmp/tools/gradle-8.11.1/bin" / ("gradle.bat" if os.name == "nt" else "gradle")
    planner = Sessions()
    with tempfile.TemporaryDirectory() as temp, PhoneService(planner, minutes=10) as service:
        fixture = Path(temp, "test-pair.json")
        fixture.write_bytes(service.pairing)
        env = dict(os.environ)
        env.pop("DEEPSEEK_API_KEY", None)
        env.pop("SHENGJING_RELAY_TOKEN", None)
        env["SHENGJING_TEST_PAIR"] = str(fixture)
        planner.counting = True
        subprocess.run([str(gradle), "--no-daemon", ":phone:testAssistedUnitTest",
                        "--tests", "*PlanPanelTest", "--tests", "*PlanWireTest",
                        "--tests", "*PhonePairTest", "--tests", "*PhoneLinkTest",
                        "--tests", "*ActivityRenderTest.assistedConsent*"],
                       cwd=root, env=env, check=True)
        if planner.totals() != (1, 0):
            raise RuntimeError("Expected exactly one authenticated application request")
        print("Android client -> temporary HTTPS relay -> mock plan: passed")


if __name__ == "__main__":
    main()
