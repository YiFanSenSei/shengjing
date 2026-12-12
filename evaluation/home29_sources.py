"""Extract only the cited RealDESED validation recordings, verifying each WAV."""
import argparse
from hashlib import sha256
import json
from pathlib import Path
import struct
from urllib.request import Request, urlopen
from zipfile import ZipFile
import zlib

URL = 'https://zenodo.org/records/20056072/files/validation.zip?download=1'


def selected_bytes(row):
    start = row['offset']
    length = row['compressed'] + 129
    if not 0 <= start < start+length <= 1586397692 or length > 16000000:
        raise ValueError('Invalid byte range')
    request = Request(URL,headers={'Range':f'bytes={start}-{start+length-1}'})
    with urlopen(request,timeout=60) as response:
        if response.status != 206 or response.headers.get('Content-Range') != (
                f'bytes {start}-{start+length-1}/1586397692'):
            raise ValueError('Server did not serve requested range. Use --archive instead.')
        data = response.read(length)
    if len(data)!=length or data[:4]!=b'PK\x03\x04':
        raise ValueError('Invalid ZIP header')
    name,extra = struct.unpack_from('<HH',data,26)
    if data[30:30+name] != row['member'].encode() or struct.unpack_from('<H',data,8)[0]!=8:
        raise ValueError('Unexpected ZIP member')
    pos = 30+name+extra
    decoder = zlib.decompressobj(-15)
    wav = decoder.decompress(data[pos:pos+row['compressed']], 16000000)
    if not decoder.eof:
        raise ValueError('Bad compressed member')
    return wav


def extract(folder,archive,fetch):
    rows=json.loads(Path(__file__).with_name('home29-realdesed.json').read_text(encoding='utf8'))
    for row in rows:
        path=folder/row['file']
        if not path.resolve().is_relative_to(folder.resolve()):
            raise ValueError('Invalid file path')
        if path.exists():
            data=path.read_bytes()
        elif archive:
            data=archive.read(row['member'])
        elif fetch:
            data=selected_bytes(row)
        else:
            raise FileNotFoundError(path)
        if sha256(data).hexdigest()!=row['sha256']:
            raise ValueError('Checksum mismatch: '+row['id'])
        if not path.exists():
            path.parent.mkdir(parents=True,exist_ok=True)
            with path.open('xb') as dest:
                dest.write(data)
    print('Verified recordings:',len(rows))


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('downloads',type=Path)
    source=parser.add_mutually_exclusive_group()
    source.add_argument('--fetch',action='store_true')
    source.add_argument('--archive',type=Path)
    args=parser.parse_args()
    if args.archive:
        with ZipFile(args.archive) as z:
            extract(args.downloads,z,False)
    else:
        extract(args.downloads,None,args.fetch)
