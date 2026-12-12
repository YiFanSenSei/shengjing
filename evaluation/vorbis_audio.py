"""Losslessly select a single Vorbis stream from digest-checked Ogg video."""
from io import BytesIO


def vorbis_audio(data):
    """Return unchanged audio pages as an sf.read-compatible stream."""
    offset, expected, serial, ended = 0, 0, None, False
    audio = BytesIO()
    while offset < len(data):
        if data[offset:offset+5] != b'OggS\x00' or offset + 27 > len(data):
            raise ValueError('Invalid Ogg header')
        body = offset + 27 + data[offset+26]
        end = body + sum(data[offset+27:body])
        if end > len(data):
            raise ValueError('Truncated Ogg page')
        flags = data[offset+5]
        stream = data[offset+14:offset+18]
        if flags & 2 and data[body:body+7] == b'\x01vorbis':
            if serial is not None:
                raise ValueError('Ambiguous Vorbis streams')
            serial = stream
        if stream == serial:
            seq = int.from_bytes(data[offset+18:offset+22], 'little')
            if ended or seq != expected:
                raise ValueError('Discontinuous Vorbis stream')
            audio.write(data[offset:end])
            expected += 1
            ended = bool(flags & 4)
        offset = end
    if not ended:
        raise ValueError('Missing or unfinished Vorbis stream')
    audio.seek(0)
    return audio
