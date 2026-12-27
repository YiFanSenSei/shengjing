"""Conservative project guard. No third-party dependencies; never prints matches."""
import argparse
from pathlib import PurePosixPath
import re
import subprocess
import sys

MAX_SIZE = 1024 * 1024
BLOCKED_DIRS = {'data', 'datasets', 'recordings', 'surveys', 'consents', 'private', 'secrets', 'logs'}
ALLOWED_SUFFIXES = {
    '.md', '.txt', '.py', '.kt', '.kts', '.java', '.xml', '.json', '.yaml', '.yml',
    '.toml', '.ini', '.cfg', '.properties', '.sh', '.ps1', '.bat', '.cmd', '.gradle',
    '.pro', '.js', '.ts', '.tsx', '.jsx', '.css', '.html', '.sql', '.proto',
}
ALLOWED_NAMES = {'.gitignore', '.gitattributes', 'codeowners', 'pre-commit', 'pre-push', 'license', '.env.example'}
# Public, reviewed binary assets (path -> exact Git blob). The blank questionnaire
# form holds no responses, names, or contact details; it is the only approved
# exception to the binary and size rules. New entries need an explicit review
# and a policy PR, never a wildcard or a directory prefix.
REVIEWED_ASSETS = {
    'docs/questionnaire/知更_调查问卷_A4竖版_4K_300DPI.pdf': '86cbd74c4b358fe30438a3c081ccd080f4c62e86',
}
# Accept the former blank form only in past snapshots. Do not allow a new
# file, including a completed questionnaire, to reuse either reviewed path.
HISTORICAL_FORM = ('docs/questionnaire/声境_调查问卷_A4竖版_4K_300DPI.pdf',
                   'ab40645f76163895aeb613b3e4a7707d90e93045')
PATTERNS = {
    'private-key': r'-----BEGIN (?:RSA |EC |OPENSSH |DSA )?PRIVATE KEY-----',
    'github-token': r'\b(?:gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{30,})\b',
    'api-key': r'\bsk-[A-Za-z0-9_-]{20,}\b',
    'team-invite': r'(?<![A-Za-z0-9_-])sj_[mlw]_[A-Za-z0-9_-]{32}',
    'cloud-access-key': r'\b(?:AKIA|ASIA)[A-Z0-9]{16}\b',
    'china-mobile': r'(?<![\w])(?:\+86[- ]?)?1[3-9]\d{9}(?!\w)',
    'china-id-shape': r'(?<!\w)[1-9]\d{5}(?:19|20)\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])\d{3}[\dXx](?!\w)',
    'local-user-path': r'(?:[A-Za-z]:[\\/]Users[\\/][^\s/\\]+|/(?:Users|home)/[^\s/]+)',
    'assigned-secret': r'''(?i)(?:api[_-]?key|access[_-]?token|secret|password)\s*[=:]\s*["'](?!REPLACE_ME|YOUR_|EXAMPLE_|PLACEHOLDER)[A-Za-z0-9_+/=-]{12,}["']''',
}
EMAIL = re.compile(r'[A-Za-z0-9_.+-]+@([A-Za-z0-9.-]+\.[A-Za-z]{2,})')
COAUTHOR = re.compile(rb'^(Co-authored-by:[ \t]+[^<>\r\n]+[ \t]+)<[^<>\s@]+@[^<>\s@]+>[ \t]*\r?$',
                      re.IGNORECASE | re.MULTILINE)

def git(*args):
    return subprocess.check_output(['git', *args], stderr=subprocess.PIPE)

def content_findings(data, *, email_scan=None):
    try:
        text = data.decode('utf-8-sig')
        email_text = text if email_scan is None else email_scan.decode('utf-8-sig')
    except UnicodeDecodeError:
        return ['non-utf8-or-binary']
    if '\0' in text:
        return ['binary-content']
    found = [name for name, regex in PATTERNS.items() if re.search(regex, text)]
    # GitHub creates squash commits with its public platform committer address.
    # Allow that exact address, never all mailboxes on github.com.
    if any(m.group(0).lower() != 'noreply@github.com' and
           m.group(1).lower() not in {'example.com', 'example.org', 'example.invalid', 'users.noreply.github.com'}
           for m in EMAIL.finditer(email_text)):
        found.append('email-address')
    return found

def path_findings(path):
    p = PurePosixPath(path.lower())
    found = []
    if any(part in BLOCKED_DIRS for part in p.parts):
        found.append('restricted-data-directory')
    if (p.name.startswith('.env') and p.name != '.env.example') or p.name == 'local.properties':
        found.append('local-secret-config')
    if path in REVIEWED_ASSETS:
        return found
    if p.suffix not in ALLOWED_SUFFIXES and p.name not in ALLOWED_NAMES:
        found.append('unapproved-file-type')
    return found

def entries(staged, ref):
    raw = git('ls-files', '--stage', '-z') if staged else git('ls-tree', '-r', '-z', ref)
    for record in raw.split(b'\0'):
        if not record:
            continue
        meta, name = record.split(b'\t', 1)
        fields = meta.decode().split()
        mode, oid = (fields[0], fields[1]) if staged else (fields[0], fields[2])
        yield mode, oid, name.decode('utf-8', errors='replace')

def scan(staged=False, history=False, ref='HEAD'):
    issues = set()
    refs = [ref]
    if history:
        refs = git('rev-list', ref).decode().splitlines()
    seen = set()
    for revision in refs:
        if not staged:
            for reason in commit_findings(revision):
                issues.add(('commit-metadata', reason))
        for mode, oid, path in entries(staged, revision):
            if (mode, oid, path) in seen:
                continue
            seen.add((mode, oid, path))
            if mode not in {'100644', '100755'}:
                issues.add(('file', 'symlink-or-submodule'))
                continue
            if history and revision != refs[0] and (path, oid) == HISTORICAL_FORM:
                continue
            for reason in path_findings(path) + content_findings(path.encode()):
                issues.add(('file', reason))
            size = int(git('cat-file', '-s', oid))
            approved = REVIEWED_ASSETS.get(path)
            if approved is not None:
                if oid != approved:
                    issues.add(('file', 'unreviewed-asset-content'))
                if size > MAX_SIZE:
                    issues.add(('file', 'reviewed-asset-over-limit'))
                continue
            if size > MAX_SIZE:
                issues.add(('file', 'over-1MiB'))
                continue
            for reason in content_findings(git('cat-file', 'blob', oid)):
                issues.add(('file', reason))
    for kind, reason in sorted(issues):
        print(f'BLOCKED: {kind}: {reason}')
    print('Privacy guard: FAILED (review locally; values and paths withheld).' if issues else 'Privacy guard: PASS (heuristic checks only).')
    return 1 if issues else 0

def commit_findings(revision):
    fields = '%an <%ae>%n%cn <%ce>%x00%an%n%cn%x00%B%x00%(trailers)'
    identities, names, message, trailers = git('show', '-s', '--format=' + fields, revision).split(b'\0')
    email_message = message.rstrip(b'\r\n')
    footer = trailers.rstrip(b'\r\n')
    # Only remove addresses from the final trailer block that Git itself parsed.
    if footer and email_message.endswith(b'\n' + footer):
        email_message = email_message[:-len(footer)] + COAUTHOR.sub(rb'\1<>', footer)
    return content_findings(identities + b'\n' + message, email_scan=names + b'\n' + email_message)

if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    group = parser.add_mutually_exclusive_group()
    group.add_argument('--staged', action='store_true')
    group.add_argument('--history', action='store_true')
    parser.add_argument('--ref', default='HEAD')
    args = parser.parse_args()
    try:
        sys.exit(scan(args.staged, args.history, args.ref))
    except (subprocess.CalledProcessError, ValueError):
        print('Privacy guard: unable to inspect Git objects; failing closed.', file=sys.stderr)
        sys.exit(2)
