"""Compare Beta 1 vs Beta 2 or a gated candidate using aligned model output and PCM."""
import argparse
from collections import Counter
import csv
import hashlib
import io
import json
from pathlib import Path
import struct
import subprocess
import tempfile
import zipfile

import numpy as np

from audio_baseline import DEMAND, ESC_SHA, MODEL_SHA, digest, mix_at_snr, read_audio
from continuous_background import ROOT, read_background
from home_replay import bundle, tracks
from impact_replay import LABELS, sources
from noisy_recognition import source_file
from ring_guard import compare_tracks, regression_free
from doorbell_probe import load_ogg
from vorbis_audio import vorbis_audio
from train_ring import NAMES, training_sources
from transfer_audio import expose_embedding, manifest

HERE = Path(__file__).parent


def validation(name='holdout21'):
    held = json.loads((HERE/(name+'.json')).read_text(encoding='utf8'))
    existing = (training_sources() + manifest(True)
                + json.loads((HERE/'holdout2.json').read_text(encoding='utf8')))
    licenses = {'CC0-1.0','CC-BY-3.0','CC-BY-4.0'}
    if name in ('holdout22','holdout24','holdout25'):
        existing += validation()
    if name in ('holdout24','holdout25'):
        existing += validation('holdout22')
    if name == 'holdout25':
        existing += validation('holdout24')
        existing += json.loads((HERE/'specialist-training.json').read_text(encoding='utf8'))
        licenses.update({'CC-BY-SA-3.0','CC-BY-SA-4.0'})
    if name in ('holdout26', 'holdout27', 'holdout28'):
        # Different devices may share a recordist. Disallow any known training
        # author, and all source IDs and checksums from previous releases.
        existing += validation() + validation('holdout22') + validation('holdout24') + validation('holdout25')
        for file in ('specialist-training','spectrum-training'):
            existing += json.loads((HERE/(file+'.json')).read_text(encoding='utf8'))
    if name == 'holdout28':
        existing += validation('holdout27')
    if name in ('holdout27','holdout28'):
        existing += validation('holdout26')
        existing += json.loads((HERE/'room-training.json').read_text(encoding='utf8'))
        licenses.add('CC-BY-SA-3.0')
    ids = {r['id'].removeprefix('fs-') for r in existing}
    hashes = {r['sha256'] for r in existing}
    authors = {r.get('author', '').casefold() for r in existing}
    if name in ('holdout26', 'holdout27', 'holdout28'):
        authors = {r.get('author','').casefold() for r in existing if r.get('split') == 'train'}
    for row in held:
        key = row['id'].removeprefix('fs-')
        author = row['author'].casefold()
        if key in ids or row['sha256'] in hashes or author in authors or (
                row['license'] not in licenses):
            raise ValueError('Unexpected holdout source: ' + key)
        ids.add(key)
        if name not in ('holdout26', 'holdout27', 'holdout28'):
            authors.add(author)
        hashes.add(row['sha256'])
    return held


def blind(folder, fetch, name='holdout21'):
    noises = []
    for archive_name in ('OHALLWAY_16k.zip', 'DWASHING_16k.zip'):
        with bundle(folder, archive_name, fetch) as archive:
            channel, = [n for n in archive.namelist() if n.endswith('ch01.wav')]
            noises.append(load_ogg(io.BytesIO(archive.read(channel)))[0])
    for item in validation(name):
        key = item['id']
        path = source_file(folder, item, fetch)
        audio = load_ogg(vorbis_audio(path.read_bytes()) if path.suffix=='.ogv' else path)[0]
        seed = int(hashlib.sha256(key.encode()).hexdigest()[:12], 16)
        room = noises[seed % 2]
        start = seed % (len(room)-len(audio)+1)
        for condition in ('clean', '10dB', '0dB'):
            mixed = audio if condition == 'clean' else mix_at_snr(
                audio, room[start:start+len(audio)], int(condition[:-2]))[0]
            group = {'holdout21':'blind','holdout22':'holdout','holdout24':'fresh24','holdout25':'fresh25','holdout26':'fresh26','holdout27':'fresh27','holdout28':'fresh28'}[name]
            yield group, key, item['label'], condition, np.pad(mixed, (16000,16000))


def development(folder, fetch):
    for g,k,label,c,a in tracks(folder,fetch):
        yield 'hard' if g=='regression' else g,k.split('/')[0],label,c,a
    rooms = {key:read_background(folder,key) for key in DEMAND}
    rows = [row for row in manifest(True) if row['split'] != 'train']
    for key,a,row,c,onset in sources(folder,rows,rooms,fetch):
        if row['split'] in ('independent','eval','val','paired'):
            yield row['split'],key.split('/')[0],row['label'],c,a


def esc(folder):
    excluded = set(json.loads((HERE/'esc-ring-exclusions.json').read_text(encoding='utf8')))
    path = folder/'ESC-50-33c8ce9.zip'
    if digest(path) != ESC_SHA:
        raise ValueError('Wrong ESC archive')
    with zipfile.ZipFile(path) as archive:
        meta, = [n for n in archive.namelist() if n.endswith('/meta/esc50.csv')]
        for r in csv.DictReader(io.StringIO(archive.read(meta).decode())):
            if r['filename'] in excluded:
                continue
            label = {'clock_alarm':'alarm', 'door_wood_knock':'knock'}.get(r['category'],'control')
            audio = read_audio(archive.read(meta.split('/meta/')[0]+'/audio/'+r['filename']))
            yield 'esc',r['filename'][:-4],label,'clean',np.pad(audio,(16000,16000))


def frame_extractor(model, scene=None):
    import tensorflow as tf
    if digest(model) != MODEL_SHA:
        raise ValueError('Wrong YAMNet graph')
    graph = expose_embedding(model.read_bytes())
    with zipfile.ZipFile(model) as archive:
        names = archive.read('yamnet_label_list.txt').decode().splitlines()
    engine = tf.lite.Interpreter(model_content=graph,num_threads=2)
    engine.allocate_tensors()
    inp = engine.get_input_details()[0]['index']
    scores, pooled = engine.get_output_details()
    indices = [names.index(n) for n in LABELS]
    cues = [names.index(n) for n in NAMES]
    def frames(audio):
        for end in range(16000, len(audio) + 1, 4000):
            engine.set_tensor(inp, audio[end-15600:end])
            engine.invoke()
            y = engine.get_tensor(scores['index'])[0]
            e = engine.get_tensor(pooled['index']).ravel().astype(np.float32) + 128
            if scene is not None:
                packed = np.rint(y*256).astype('uint8')
                if len(packed) != 521 or not np.array_equal(packed/256, y):
                    raise ValueError('Unexpected scene output format')
                scene.write(packed.tobytes())
            yield y[indices], e, y[cues]
    return frames


def prepare(model, streams, binary, cue_peaks=None, *, scene=None):
    frames = frame_extractor(model) if scene is None else frame_extractor(model, scene)
    records = []
    with binary.open('wb') as output:
        for stream in streams:
            for group,key,label,condition,audio in stream:
                records.append((group,key,label,condition,len(audio)))
                peak = np.zeros(len(NAMES), dtype=np.float32) if cue_peaks is not None else None
                output.write(struct.pack('>i',len(audio)))
                output.write(audio.astype('>f4').tobytes())
                for raw, embedding, cue in frames(audio):
                    if peak is not None:
                        np.maximum(peak, cue, out=peak)
                    output.write(np.concatenate((raw,embedding,cue)).astype('>f4').tobytes())
                if peak is not None:
                    cue_peaks.append(peak)
        output.write(struct.pack('>i',-1))
    return records


def run(binary, records, resonance=False, wideband=False, specialist=False, spectral=False, room=False,
        knock=False, contrast=False, recovery=False, temporal=False, first=False, fold_weights=None):
    if sum((resonance, wideband, specialist, spectral, room, knock, contrast, recovery, temporal)) > 1:
        raise ValueError('Select a single candidate')
    if not temporal and (first or fold_weights is not None):
        raise ValueError('A verifier replacement requires a temporal replay')
    with tempfile.TemporaryDirectory() as classes:
        engine = ROOT/'agent/engine/src/main/java/org/shengjing/core'
        sources = {p.name: p for p in engine.glob('*.java')}
        if first:
            sources['TemporalBell.java'] = HERE/'temporal-first/TemporalBell.java'
        if fold_weights is not None:
            sources['TemporalWeights.java'] = fold_weights
        subprocess.run(['javac','-encoding','UTF-8','-d',classes,*sources.values(),
                        HERE/'RingReplay.java'],check=True)
        with binary.open('rb') as stream:
            command = ['java','-cp',classes,'RingReplay']
            if temporal:
                command.append('--temporal')
            elif recovery:
                command.append('--recovery')
            elif contrast:
                command.append('--contrast')
            elif knock:
                command.append('--knock')
            elif resonance:
                command.append('--resonance')
            elif wideband:
                command.append('--wideband')
            elif room:
                command.append('--room')
            elif spectral:
                command.append('--spectral')
            elif specialist:
                command.append('--specialist')
            output = subprocess.check_output(command,stdin=stream,text=True)
    return [list(r)+[json.loads(line)] for r,line in zip(records,output.splitlines(),strict=True)]


def summarize(records, resonance=False, wideband=False, specialist=False, spectral=False, room=False, knock=False):
    if sum((resonance, wideband, specialist, spectral, room, knock)) > 1:
        raise ValueError('Select a single candidate')
    versions = ('beta2','resonance') if resonance else ('beta1','beta2')
    if wideband:
        versions = ('beta2','wideband')
    if specialist:
        versions = ('wideband','specialist')
    if spectral:
        versions = ('specialist','spectral')
    if room:
        versions = ('spectral','room')
    if knock:
        versions = ('rc2','rc3')
    groups = {}
    for group, key, label, condition, n, results in records:
        result = groups.setdefault('/'.join((group,condition,label)), {})
        for version, actions in zip(versions,results,strict=True):
            # For paired tracks the ground-truth alarm begins after the specified gap.
            start = 1000*(1+int(condition)) if group=='paired' else 0
            emitted = [k for k,update,t in actions if not update and t>=start]
            revised = [k for k,update,t in actions if update and t>=start]
            measures = result.setdefault(version,Counter())
            measures.update(clips=1, first_correct=int(emitted[:1]==[label]), hits=int(label in emitted),
                            first_alarm=int(emitted[:1]==['alarm']),
                            first_doorbell=int(emitted[:1]==['doorbell']),
                            first_uncertain=int(emitted[:1]==['uncertain_ring']),
                            first_knock=int(emitted[:1]==['knock']),
                            silent_revisions=len(revised), missed=int(not emitted), requests=len(emitted),
                            alarm=int('alarm' in emitted), doorbell=int('doorbell' in emitted),
                            uncertain=int('uncertain_ring' in emitted),
                            alarm_with_revision=int('alarm' in emitted+revised),
                            doorbell_with_revision=int('doorbell' in emitted+revised))
            if knock:
                measures.update(knock=int('knock' in emitted), knock_requests=emitted.count('knock'))
    return groups


def explain_fresh(records, peaks):
    """Per-recording raw YAMNet peaks and actual requests. Never export audio or vectors."""
    report = []
    for (group,key,label,condition,_,versions), peak in zip(records,peaks,strict=True):
        if group != 'fresh24':
            raise ValueError('Only use this report for licensed fresh24 sources')
        strongest = max((i for i,n in enumerate(NAMES) if n != 'Silence'),key=peak.__getitem__)
        def first(actions):
            return next((kind for kind,revision,_ in actions if not revision), 'missed')
        report.append(dict(id=key,condition=condition,label=label,
                           before=first(versions[0]),after=first(versions[1]),
                           doorbell_peak=float(max(peak[0],peak[1])),alarm_clock_peak=float(peak[7]),
                           strongest_cue=NAMES[strongest] if peak[strongest] else None,
                           strongest_peak=float(peak[strongest])))
    return report


if __name__=='__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('downloads','model','output'):
        parser.add_argument(arg,type=Path)
    parser.add_argument('--fetch',action='store_true')
    parser.add_argument('--development',action='store_true')
    parser.add_argument('--esc',action='store_true')
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--knock', action='store_true',
                      help='compare RC2 vs RC3 knock pairs with enhanced and temporal recognition')
    mode.add_argument('--resonance',action='store_true',
                      help='compare frozen Beta 2 against mechanical resonance')
    mode.add_argument('--wideband',action='store_true',
                      help='compare frozen Beta 2 against high partials and sustained chimes')
    mode.add_argument('--specialist',action='store_true',
                      help='compare Beta 4 and the learned specialist')
    mode.add_argument('--spectral',action='store_true',
                      help='compare Beta 5 and the causal spectral advisor')
    mode.add_argument('--room',action='store_true',
                      help='compare Beta 6 against the room-augmented classifier')
    batch = parser.add_mutually_exclusive_group()
    batch.add_argument('--fresh28',action='store_true',
                       help='independent benchmark for the log-mel experiment')
    batch.add_argument('--fresh27',action='store_true',
                       help='separate test on the new bell and clock collection')
    batch.add_argument('--fresh26',action='store_true',
                       help='separate test from BigSoundBank and SoundBible')
    batch.add_argument('--fresh25',action='store_true',
                       help='replay the additional Wikimedia collection by itself')
    batch.add_argument('--fresh24',action='store_true',
                        help='run the new recordings separately from all prior replay sets')
    parser.add_argument('--cue-report',type=Path,help='per-track evidence for --fresh24 only')
    parser.add_argument('--require-safe',action='store_true',
                        help='exit nonzero if any tested clip loses a correct first alert or gains a cross-error')
    args = parser.parse_args()
    if (args.fresh24 or args.fresh25 or args.fresh26 or args.fresh27 or args.fresh28) and (args.development or args.esc):
        parser.error('Fresh batches are separate from --development and --esc')
    if args.cue_report and (not args.fresh24 or not args.wideband or
                            args.cue_report.resolve()==args.output.resolve()):
        parser.error('--cue-report needs --fresh24 --wideband and a separate output path')
    fresh = next((f'holdout{n}' for n in (24,25,26,27,28) if getattr(args, f'fresh{n}')), None)
    streams = ([blind(args.downloads,args.fetch,fresh)] if fresh else
               [blind(args.downloads,args.fetch), blind(args.downloads,args.fetch,'holdout22')])
    if args.development:
        streams.append(development(args.downloads,args.fetch))
    if args.esc:
        streams.append(esc(args.downloads))
    with tempfile.TemporaryDirectory() as cache:
        binary = Path(cache)/'tracks.bin'
        peaks = [] if args.cue_report else None
        records = prepare(args.model,streams,binary,peaks)
        tracks_out = run(binary,records,args.resonance,args.wideband,args.specialist,args.spectral,args.room,args.knock)
        report = summarize(tracks_out,args.resonance,args.wideband,args.specialist,args.spectral,args.room,args.knock)
    args.output.write_text(json.dumps(report,indent=2,sort_keys=True)+'\n',encoding='utf8')
    if args.cue_report:
        args.cue_report.write_text(json.dumps(explain_fresh(tracks_out,peaks),indent=2)+'\n',encoding='utf8')
    changes = compare_tracks(tracks_out)
    print(json.dumps(changes,sort_keys=True))
    if args.require_safe and not regression_free(changes):
        raise SystemExit('Additional errors on individual tracks. See counters above.')
