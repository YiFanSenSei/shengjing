"""Verify pinned RealDESED subsets or fetch missing WAVs by ZIP range."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import struct
from urllib.request import Request, urlopen
from zipfile import ZipFile
import zlib

HERE = Path(__file__).resolve().parent
RECORD = 'https://zenodo.org/records/20056072'
ARCHIVE_BYTES = {'train': 5_647_895_421, 'test': 1_508_251_418}
# The additional evaluation recordings come from unused members of train.zip.
SUBSETS = {
    'train': ('time30-train.json', 'train'),
    'test': ('time30-test.json', 'test'),
    'extra': ('time31-sources.json', 'train'),
    # Both home32 roles use the official training archive. The local split is
    # frozen independently before development. Never fetch the holdout by default.
    'home32-dev': ('home32-dev.json', 'train'),
    'home32-holdout': ('home32-holdout.json', 'train'),
    # Mixed source archives. This is a separate local, creator-disjoint panel.
    'home33': ('home33-sources.json', None),
    # Different WAVs by the enrollment creators, for the separate household exercise.
    'family33': ('family33-sources.json', None),
}
LIMIT = 16_000_000
HEADER_ALLOWANCE = 1024


def validate_home32(row, split):
    role = {'home32-dev': 'development', 'home32-holdout': 'holdout', 'home33': 'holdout',
            'family33': 'family_probe'}[split]
    labels = {'door': 'doorbell', 'wake': 'alarm', 'call': 'control',
              'oven': 'control', 'clatter': 'control'}
    if split == 'home33':
        labels['entry'] = 'doorbell'
    if split == 'family33':
        labels = {name: 'doorbell' for name in ('door', 'entry', 'bell')}
    origin = row.get('subgroup')
    group = row['id'] if row.get('license') == 'CC0-1.0' else re.sub(
        r'[\W_]+', '', row.get('author', '').casefold())
    spans = row.get('intervals_ms')
    if (row.get('role') != role or origin not in labels or row.get('label') != labels[origin]
            or row.get('license') not in ('CC0-1.0', 'CC-BY-4.0')
            or not group or row.get('group') != group or not row.get('author')
            or not isinstance(spans, list) or bool(spans) != (origin != 'clatter')
            or any(not isinstance(s, list) or len(s) != 2 or any(type(t) is not int for t in s)
                   or not 0 <= s[0] < s[1] <= 120_000 for s in spans)
            or spans != sorted(spans)):
        raise ValueError('Inconsistent home32 role, source, label or intervals for ' + row['id'])


def manifest(split):
    filename, fixed_split = SUBSETS[split]
    rows = json.loads((HERE / filename).read_text(encoding='utf8'))
    seen, groups, hashes = set(), set(), set()
    for row in rows:
        key = row['id']
        if not re.fullmatch(r'realdesed-[0-9]{6}', key) or key in seen:
            raise ValueError('Invalid or duplicate recording ID')
        seen.add(key)
        name = key[-6:] + '.wav'
        archive_split = fixed_split or row['split']
        if archive_split not in ARCHIVE_BYTES:
            raise ValueError('Unknown archive')
        if (row['source'] != RECORD or row['split'] != archive_split
                or row['member'] != 'audio/' + name or row['file'] != f'realdesed-{archive_split}/' + name
                or not re.fullmatch(r'[0-9a-f]{64}', row['sha256'])):
            raise ValueError('Invalid source metadata for ' + key)
        start, size = row['offset'], row['compressed']
        if (type(start) is not int or type(size) is not int or not 0 < size <= LIMIT
                or not 0 <= start < start + size <= ARCHIVE_BYTES[archive_split]):
            raise ValueError('Invalid ZIP range for ' + key)
        if split.startswith('home32-') or split in ('home33', 'family33'):
            validate_home32(row, split)
            if (split != 'family33' and row['group'] in groups) or row['sha256'] in hashes:
                raise ValueError('Duplicate home32 source group or content for ' + key)
            groups.add(row['group'])
            hashes.add(row['sha256'])
    return rows


def unpack(row, data):
    """The start of data must coincide with the member's local ZIP header."""
    if len(data) < 30 or data[:4] != b'PK\x03\x04':
        raise ValueError('Invalid ZIP header for ' + row['id'])
    flags, method = struct.unpack_from('<HH', data, 6)
    name, extra = struct.unpack_from('<HH', data, 26)
    pos = 30 + name + extra
    end = pos + row['compressed']
    if (flags & 1 or method != 8 or data[30:30+name] != row['member'].encode('ascii')
            or pos > HEADER_ALLOWANCE or end > len(data)):
        raise ValueError('Invalid or truncated ZIP member for ' + row['id'])
    decoder = zlib.decompressobj(-15)
    wav = decoder.decompress(data[pos:end], LIMIT + 1)
    if not decoder.eof or decoder.unused_data or len(wav) > LIMIT:
        raise ValueError('Invalid DEFLATE stream for ' + row['id'])
    return wav


def fetch_member(row):
    split = row['split']
    total = ARCHIVE_BYTES[split]
    start = row['offset']
    stop = min(start + row['compressed'] + HEADER_ALLOWANCE, total)
    interval = f'{start}-{stop-1}'
    request = Request(f'{RECORD}/files/{split}.zip?download=1',
                      headers={'Range': 'bytes=' + interval, 'Accept-Encoding': 'identity'})
    with urlopen(request, timeout=75) as response:
        if (response.status != 206
                or response.headers.get('Content-Range') != f'bytes {interval}/{total}'):
            raise ValueError('Expected a partial response from Zenodo. Use --archive for a local ZIP.')
        data = response.read(stop - start + 1)
    if len(data) != stop - start:
        raise ValueError('Wrong response length for ' + row['id'])
    return unpack(row, data)


def verify(folder, row, archive=None, fetch=False):
    path = folder / row['file']
    if not path.resolve().is_relative_to(folder.resolve()):
        raise ValueError('Invalid destination')
    exists = path.exists()
    if exists:
        with path.open('rb') as stream:
            data = stream.read(LIMIT + 1)
    elif archive is not None:
        info = archive.getinfo(row['member'])
        if info.file_size > LIMIT or info.compress_size != row['compressed']:
            raise ValueError('Unexpected ZIP entry for ' + row['id'])
        data = archive.read(info)
    elif fetch:
        data = fetch_member(row)
    else:
        raise FileNotFoundError(path)
    if (len(data) > LIMIT or not data.startswith(b'RIFF') or data[8:12] != b'WAVE'
            or hashlib.sha256(data).hexdigest() != row['sha256']):
        raise ValueError('Checksum or WAV mismatch for ' + row['id'])
    if not exists:
        path.parent.mkdir(parents=True, exist_ok=True)
        with path.open('xb') as stream:
            stream.write(data)
    return not exists


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('downloads', type=Path, help='Directory outside the repository')
    parser.add_argument('--split', choices=SUBSETS, help='Default: train and test. Extra uses train.zip.')
    parser.add_argument('--id', help='Select one recording, e.g. realdesed-000521')
    source = parser.add_mutually_exclusive_group()
    source.add_argument('--fetch', action='store_true', help='Download only missing files from Zenodo')
    source.add_argument('--archive', type=Path, help='Local original ZIP. Requires --split.')
    args = parser.parse_args()
    if args.archive and not args.split:
        parser.error('--archive requires --split')
    splits = [args.split] if args.split else ('train', 'test')
    if args.id is not None and args.split is None:
        splits = SUBSETS
    rows = [row for split in splits for row in manifest(split)
            if args.id is None or row['id'] == args.id]
    if not rows or (args.id is not None and len(rows) != 1):
        parser.error('Select an existing ID in the specified split')
    if args.archive:
        if len({row['split'] for row in rows}) != 1:
            parser.error('Mixed archives need separate --id selections, or use --fetch')
        with ZipFile(args.archive) as z:
            added = sum(verify(args.downloads, row, archive=z) for row in rows)
    else:
        added = sum(verify(args.downloads, row, fetch=args.fetch) for row in rows)
    print(f'Verified {len(rows)} WAVs, added {added}.')


if __name__ == '__main__':
    main()
