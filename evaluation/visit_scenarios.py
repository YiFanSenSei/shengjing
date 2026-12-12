"""Build a self-contained replay from the production Java visit engine (JDK 17)."""
import argparse
import json
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
SRC = ROOT / 'agent/engine/src/main/java'
DEFAULT = ROOT / 'tmp/v11/来访助手演练.html'


def scenarios():
    home = os.environ.get('JAVA_HOME')
    java = Path(home) / 'bin' if home else Path()
    with TemporaryDirectory() as directory:
        subprocess.run([java / 'javac', '-encoding', 'UTF-8', '-sourcepath', SRC,
                        '-d', directory, HERE / 'VisitScenarios.java'], check=True)
        lines = subprocess.check_output([java / 'java', '-cp', directory, 'VisitScenarios'],
                                        encoding='utf-8').splitlines()
    plans, states = {}, {}
    for line in lines:
        (history, mode, step, ack, branch, effective, strategy, reason, phase,
         seen, repeats, following, message) = line.split('\t')
        plans[history + mode] = dict(effective=effective, strategy=strategy, reason=reason)
        key = f'{history}{mode}/{step}/{ack}/{branch}'
        states[key] = dict(phase=phase, seen=seen == 'true', repeats=int(repeats),
                           following=following, message=message)
    if len(plans) != 15 or len(states) != 645:
        raise ValueError('Unexpected replay dimensions')
    return dict(plans=plans, states=states)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path, nargs='?', default=DEFAULT)
    args = parser.parse_args()
    if args.output.suffix.lower() != '.html' or args.output.resolve() == HERE / 'visit_scenarios.html':
        parser.error('Choose a separate HTML destination')
    payload = json.dumps(scenarios(), ensure_ascii=False, separators=(',', ':')).replace('<', r'\u003c')
    template = (HERE / 'visit_scenarios.html').read_text(encoding='utf-8')
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(template.replace('/*REPLAY*/', payload), encoding='utf-8', newline='\n')
    print(args.output)


if __name__ == '__main__':
    main()
