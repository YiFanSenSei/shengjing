"""Exercise temporary paired and team HTTPS relays with synthetic replies only."""
from base64 import b64encode
from contextlib import contextmanager
import os
from pathlib import Path
import subprocess
import tempfile
from threading import Thread

from relay import server
from relay.access import Invites
from relay.phone import Sessions, configure_java
from relay.phone_tls import PhoneService, _certificate


@contextmanager
def team_link(folder):
    context, der = _certificate(server.HOST)
    invites = Invites(folder / "team.sqlite3")
    _, token = invites.issue(hours=1, daily_limit=1)

    class TeamRelay(server.Relay):
        def finish_request(self, request, client_address):
            request.settimeout(4)
            with context.wrap_socket(request, server_side=True) as conn:
                super().finish_request(conn, client_address)

    with TeamRelay(0, None, server.Planner(), invites=invites) as relay:
        fixture = folder / "team.txt"
        fixture.write_text(f"{relay.server_port}\n{b64encode(der).decode('ascii')}\n{token}\n",
                           encoding="ascii")
        worker = Thread(target=relay.serve_forever, args=(0.05,), daemon=True)
        worker.start()
        try:
            yield fixture
        finally:
            relay.shutdown()
            worker.join()
        if invites.entries()[0]["used"] != 1:
            raise RuntimeError("Expected one charged mock plan for the test invitation")


def main():
    configure_java()
    root = Path(__file__).resolve().parents[1]
    gradle = root / "tmp/tools/gradle-8.11.1/bin" / ("gradle.bat" if os.name == "nt" else "gradle")
    planner = Sessions()
    with (tempfile.TemporaryDirectory() as temp, PhoneService(planner, minutes=10) as service,
          team_link(Path(temp)) as team):
        fixture = Path(temp, "test-pair.json")
        fixture.write_bytes(service.pairing)
        env = dict(os.environ)
        env.pop("DEEPSEEK_API_KEY", None)
        env.pop("SHENGJING_RELAY_TOKEN", None)
        env["SHENGJING_TEST_PAIR"] = str(fixture)
        env["SHENGJING_TEST_TEAM"] = str(team)
        planner.counting = True
        subprocess.run([str(gradle), "--no-daemon", ":phone:testAssistedUnitTest", "--rerun",
                        "--tests", "*PlanPanelTest", "--tests", "*PlanWireTest",
                        "--tests", "*PhonePairTest", "--tests", "*PhoneLinkTest",
                        "--tests", "*TeamLinkTest",
                        "--tests", "*ActivityRenderTest.assistedConsent*"],
                       cwd=root, env=env, check=True)
        if planner.totals() != (1, 0):
            raise RuntimeError("Expected exactly one authenticated application request")
    print("Android client -> paired and team HTTPS relays -> mock plans: passed")


if __name__ == "__main__":
    main()
