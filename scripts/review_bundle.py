"""Export the runnable, network-free judging sources, never the working directory.

Use a fresh output directory. Inventory comes from version control. The only
external input is the pinned, publicly distributed YAMNet model. A separate
application ID avoids touching the owner's normal installation.
"""
import argparse
import hashlib
import json
from pathlib import Path, PurePosixPath
import re
import subprocess
import sys
from zipfile import ZipFile

if __package__:
    from . import bootstrap, privacy_guard
else:
    import bootstrap
    import privacy_guard

ROOT = Path(__file__).resolve().parents[1]
APP = 'org.shengjing.jury'
ASSETS = 'apps/phone/src/main/assets/'
BASE = {
    'settings.gradle', 'build.gradle', 'gradle.properties', 'agent/engine/build.gradle',
    'apps/phone/build.gradle', 'apps/phone/src/main/AndroidManifest.xml',
    ASSETS+'LiteRT-LICENSE.txt', 'scripts/bootstrap.py', 'scripts/check_apk_pages.py',
    'relay/__init__.py', 'relay/protocol.py', 'relay/test_protocol.py',
    'evaluation/PlannerBench.java', 'evaluation/planner32-cases.json',
    'evaluation/planner32-result.json', 'evaluation/review_drafts.py',
    'evaluation/review_evidence.py', 'evaluation/evidence-template.html',
    'evaluation/plan-trial.html', 'evaluation/field-observer.html',
    'evaluation/temporal-results.json', 'evaluation/temporal-f-results.json',
    'evaluation/temporal-validation.json', 'evaluation/temporal-f-development.json',
    'evaluation/home32-first-results.json', 'evaluation/home32-final-results.json',
    'evaluation/home33-results.json', 'evaluation/home33-sources.json',
    'evaluation/split33-audit.json', 'evaluation/fs32-results.json',
    'evaluation/family32-results.json', 'evaluation/family33-sources.json',
    'docs/review-source.md',
}
JAVA = re.compile(r'(?:apps/phone/src/(?:test|main)/java/org/shengjing/phone|'
                  r'agent/engine/src/(?:test|main)/java/org/shengjing/core)/[A-Za-z][A-Za-z0-9]*\.java')
RESOURCE = re.compile(r'apps/phone/src/main/res/(?:anim|drawable|mipmap-[a-z0-9-]+|xml|values)/[a-z0-9_]+\.xml')
FORBIDDEN = re.compile(
    r'武汉大学|武大|Wuhan\s*University|(?<![A-Za-z])whu(?![A-Za-z])|\.edu\.cn|校内|'
    r'YiFanSenSei|shengjing704|sj_w_|[A-Z]:[\\/](?:Users|软创赛)[\\/]|\.git(?:[\\/]|$)', re.I)
SUBSTITUTIONS = (
    ('org.shengjing.phone', APP), ('声境·测试版', '声境·评审版'),
    ('校内', '可选'), ('whu', 'partner'), ('WHU', 'PARTNER'), ('sj_w', 'sj_p'), ('sj_W', 'sj_P'),
    ('CAMPUS', 'OPTIONAL'), ('campus', 'optional'),
)


def allowed(name, required):
    return bool(name in required or JAVA.fullmatch(name) or RESOURCE.fullmatch(name))


def scan(name, data):
    try:
        text = data.decode('utf8')
    except UnicodeError:
        raise ValueError('Unexpected binary in source export') from None
    if (FORBIDDEN.search(text) or FORBIDDEN.search(name) or privacy_guard.content_findings(data)
            or privacy_guard.path_findings(name)):
        raise ValueError('Identity or privacy review required in '+name)


def transform(name, data):
    text = data.decode('utf8').replace('\r\n', '\n')
    if name.startswith('apps/phone/'):
        for original, neutral in SUBSTITUTIONS:
            text = text.replace(original, neutral)
        name = name.replace('/org/shengjing/phone/', '/org/shengjing/jury/')
    if name == 'settings.gradle':
        text = text.replace(", ':watchProbe'", "")
        text = '\n'.join(line for line in text.splitlines() if ':watchProbe' not in line)+'\n'
    if name == 'apps/phone/build.gradle':
        start = text.index('        assisted {')
        end = text.index('    }\n    compileOptions', start)
        text = text[:start]+text[end:]
        if ("applicationId '"+APP+"'" not in text or "namespace '"+APP+"'" not in text or
                text.count("'CLOUD_PLANS', 'false'") != 2 or "'CLOUD_PLANS', 'true'" in text):
            raise ValueError('Non-offline app configuration')
    if name == 'apps/phone/src/main/AndroidManifest.xml':
        if any(x in text for x in ('permission.INTERNET', 'android:debuggable="true"', 'usesCleartextTraffic="true"')):
            raise ValueError('Unexpected permission or flag')
    if name == 'docs/review-source.md':
        name = 'README.md'
    if name == 'evaluation/planner32-result.json':
        report = json.loads(text)
        if report['mode'] != 'campus':
            raise ValueError('Expected the real paired result')
        report['mode'] = 'recorded-optional-model'
        text = json.dumps(report, indent=2)+'\n'
    result = text.encode('utf8')
    scan(name, result)
    return name, result


def read_source(name):
    f = ROOT/name
    if f.is_symlink() or not f.is_file() or not f.resolve().is_relative_to(ROOT):
        raise ValueError('Untrusted input '+name)
    return f.read_bytes()


def inventory():
    # Only names known to Git, including the reviewed staging area of the current change.
    raw = subprocess.check_output(['git', '-c', f'safe.directory={ROOT.as_posix()}',
                                   'ls-files', '--stage', '-z'], cwd=ROOT)
    result = set()
    for line in raw.decode('utf8').split('\0'):
        if not line:
            continue
        meta, name = line.split('\t', 1)
        mode, _, stage = meta.split()
        if stage != '0':
            raise ValueError('Resolve repository conflicts before exporting')
        if mode in ('100644', '100755'):
            result.add(name)
    return result


def build_sources(tracked):
    bootstrap_source = read_source('scripts/bootstrap.py').decode('utf8')
    credits = set(re.findall(r'''['"](evaluation/[a-z0-9-]+\.json)['"]''', bootstrap_source))
    if not {'evaluation/room-training.json','evaluation/transfer-credits.json'} <= credits:
        raise ValueError('Check the bootstrap credit paths')
    permitted = {'evaluation/'+name+'.json' for name in (
        'transfer-credits','ring-training','specialist-training','spectrum-training','room-training','home32-dev')}
    if credits - permitted:
        raise ValueError('Review new training attributions before exporting')
    required = BASE | credits
    if not required <= tracked:
        raise ValueError('Missing tracked inputs: '+', '.join(sorted(required - tracked)))
    result = {}
    for name in sorted(tracked):
        if allowed(name, required):
            target, data = transform(name, read_source(name))
            if target in result:
                raise ValueError('Duplicate export path')
            result[target] = data
    for item in ('MainActivity.java', 'PlanProvider.java', 'Policy.java', 'BellMelody.java', 'PolicyTest.java'):
        if not any(s.endswith('/'+item) for s in result):
            raise ValueError('Missing application or test source '+item)
    return result


def export(dest, model):
    if dest.exists():
        raise FileExistsError('Choose a new review folder')
    data = model.read_bytes()
    if hashlib.sha256(data).hexdigest() != bootstrap.MODEL_SHA:
        raise ValueError('Unexpected YAMNet model')
    sources = build_sources(inventory())
    sources[ASSETS+'yamnet.tflite'] = data
    dest.mkdir(parents=True)
    for name, contents in sources.items():
        path = dest/PurePosixPath(name)
        if not path.resolve().is_relative_to(dest.resolve()):
            raise ValueError('Invalid output path')
        path.parent.mkdir(parents=True, exist_ok=True)
        with path.open('xb') as stream:
            stream.write(contents)
    # The model is already pinned and present, so bootstrap only materializes
    # the label list and public credits. Do not recurse over unreviewed files.
    subprocess.run([sys.executable, '-I', '-B', '-X', 'utf8', 'scripts/bootstrap.py', '--model'],
                   cwd=dest, check=True)
    for asset in ('credits.txt','yamnet_label_list.txt'):
        name = ASSETS+asset
        sources[name] = (dest/name).read_bytes()
        scan(name, sources[name])
    # Rebuild strictly from the neutral, exported aggregates, not live requests.
    name = 'evaluation/evidence.html'
    subprocess.run([sys.executable, '-E', '-s', '-B', '-X', 'utf8',
                    'evaluation/review_evidence.py', name], cwd=dest, check=True)
    sources[name] = (dest/name).read_bytes()
    scan(name, sources[name])
    if {p.relative_to(dest).as_posix() for p in dest.rglob('*') if p.is_file()} != set(sources):
        raise ValueError('Unexpected export content')
    for name, expected in sources.items():
        if (dest/name).read_bytes() != expected:
            raise ValueError('Export changed during write')
    return len(sources)


def inspect_apk(path):
    # Validate program/resource strings separately from compressed third-party
    # model bytes. This does not substitute for certificate and manifest checks.
    with ZipFile(path) as archive:
        if len(set(archive.namelist())) != len(archive.namelist()) or archive.testzip():
            raise ValueError('Damaged or duplicate APK member')
        model = archive.read('assets/yamnet.tflite')
        if hashlib.sha256(model).hexdigest() != bootstrap.MODEL_SHA:
            raise ValueError('Unexpected model in APK')
        manifest = archive.read('AndroidManifest.xml')
        for bad in ('android.permission.INTERNET', 'org.shengjing.phone'):
            if any(bad.encode(codec) in manifest for codec in ('utf8','utf-16-le')):
                raise ValueError('Unexpected review app identity or network access')
        if not any(APP.encode(codec) in manifest for codec in ('utf8','utf-16-le')):
            raise ValueError('Unexpected package name')
        if not any(re.fullmatch(r'classes\d*\.dex', n) for n in archive.namelist()):
            raise ValueError('Missing program')
        for name in archive.namelist():
            if name.endswith(('.dex','.arsc','.xml','.txt')):
                data = archive.read(name)
                for codec in ('utf8','utf-16-le'):
                    text = data.decode(codec, errors='ignore')
                    if FORBIDDEN.search(text) or any(re.search(expr, text)
                            for expr in privacy_guard.PATTERNS.values()):
                        raise ValueError('Unexpected marker in '+name)
        for name in ('credits.txt','yamnet_label_list.txt','LiteRT-LICENSE.txt'):
            scan(ASSETS+name, archive.read('assets/'+name))


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('--model', type=Path, help='Existing checksum-verified YAMNet .tflite')
    cli.add_argument('--dest', type=Path, help='New destination for anonymous sources')
    cli.add_argument('--check-apk', type=Path, help='Review an already built offline APK')
    args = cli.parse_args()
    if bool(args.dest) != bool(args.model) or not (args.dest or args.check_apk):
        cli.error('Specify --model and --dest together, or --check-apk')
    if args.dest:
        print('Source files written:', export(args.dest,args.model))
    if args.check_apk:
        inspect_apk(args.check_apk)
        print('Review APK passed identity and asset checks.')


if __name__ == '__main__':
    main()
