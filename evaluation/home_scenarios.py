"""Create a standalone, fixed-input household assistant exercise with a JDK 17."""
import argparse
import json
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
SRC = ROOT / 'agent/engine/src/main/java'
DEFAULT = ROOT / 'tmp/v12/家庭助手演练.html'
TEMPLATE = HERE / 'home_scenarios.html'


def scenarios():
    home = os.environ.get('JAVA_HOME')
    java = Path(home) / 'bin' if home else Path()
    with TemporaryDirectory() as directory:
        subprocess.run([java / 'javac', '-encoding', 'UTF-8', '-sourcepath', SRC,
                        '-d', directory, HERE / 'HomeScenarios.java'], check=True)
        lines = subprocess.check_output([java / 'java', '-cp', directory, 'HomeScenarios'],
                                        encoding='utf-8').splitlines()
    states = {}
    phases = {'DRAFT', 'CHECK', 'LISTENING', 'BLOCKED', 'DONE', 'STOPPED', 'EXPIRED'}
    for line in lines:
        key, time, event, title, detail, tasks, count, actions, saved, moves = line.split('\t')
        items = []
        for task in tasks.split('|') if tasks else []:
            label, minutes, status = task.split('/')
            if status not in phases or not 1 <= int(minutes) <= 120:
                raise ValueError('Invalid task row')
            items.append(dict(label=label, minutes=int(minutes), status=status))
        if int(count) != sum(t['status'] in {'CHECK', 'LISTENING', 'BLOCKED'} for t in items):
            raise ValueError('Displayed tasks disagree with agent')
        next_states = []
        for move in moves.split('|') if moves else []:
            label, target = move.split('/')
            next_states.append(dict(label=label, key=target))
        row = dict(time=time, event=event, title=title, detail=detail, items=items,
                   active=int(count), requests=int(actions), votes=int(saved), moves=next_states)
        if states.setdefault(key, row) != row:
            raise ValueError('Branch prefix changed')

    reached = set()

    def walk(key, path):
        if key in path or key not in states or (path and key[0] != path[0]):
            raise ValueError('Invalid state graph')
        reached.add(key)
        return sum(walk(m['key'], path + [key]) for m in states[key]['moves']) or 1

    paths = [walk(key, []) for key in 'abc']
    if paths != [3, 3, 2] or reached != set(states):
        raise ValueError('Missing replay branches')
    return states


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path, nargs='?', default=DEFAULT)
    output = parser.parse_args().output
    if output.suffix.lower() != '.html' or output.resolve() == TEMPLATE:
        parser.error('Choose a separate HTML destination')
    states = scenarios()
    data = json.dumps(states, ensure_ascii=False, separators=(',', ':')).replace('<', r'\u003c')
    template = TEMPLATE.read_text(encoding='utf-8')
    if template.count('/*REPLAY*/') != 1:
        raise ValueError('Expected a single replay slot')
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(template.replace('/*REPLAY*/', data), encoding='utf-8', newline='\n')
    print(f'{len(states)} states, 8 paths: {output}')


if __name__ == '__main__':
    main()
