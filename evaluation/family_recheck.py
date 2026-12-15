"""Whole-file, post-save replay. Never score a sample used for a room check.

The same creator is only a proxy for the same household. Every profile with a
paired file stays in the denominator even if enrollment fails. We use no second
personalization feature (e.g. a pre-existing embedding or an alarm profile).
"""
from collections import Counter

if __package__:
    from . import home33_replay, melody_replay as replay, split_audit, time30_fetch, timed_replay
else:
    import home33_replay
    import melody_replay as replay
    import split_audit
    import time30_fetch
    import timed_replay

LOCK = 'ad86bd879d553e2e2d4dafed1878739a25a112dcdb090514c138f54ef2875f0f'


def sources(profiles, annotation_files=None):
    rows = time30_fetch.manifest('family33')
    split_audit.check_lock(rows, LOCK, {'sha256'})
    known = {r['id']:r['sha256'] for group in split_audit.pools().values() for r in group}
    lessons = {h:{k for k,_,_ in d['spans_ms']} for h,d in profiles.items()}
    if annotation_files:
        creators = split_audit.creators(annotation_files, set(known) | {r['id'] for r in rows}
                                        | set().union(*lessons.values()))
    for r in rows:
        if r['id'] in known or r['sha256'] in known.values():
            raise ValueError('File already included in another panel')
        if r['profiles'] != sorted(set(r['profiles'])) or not r['profiles']:
            raise ValueError('Invalid paired profiles')
        for h in r['profiles']:
            if h not in profiles or r['id'] in lessons[h]:
                raise ValueError('These files must not include any lesson or fourth ring')
            if annotation_files:
                author = creators[r['id']]
                if len(author) != 1 or any(creators[x] != author for x in lessons[h]):
                    raise ValueError('Creator not confirmed by the source annotation files')
    return rows


def status(gate):
    total = sum((Counter(c) for c in gate.values()), Counter())
    if total['standard']:
        if len(total) != 1:
            raise ValueError('Contradictory status for an ordinary melody')
        return 'standard'
    successful = total['preview_verified'] + total['preview_simulated_confirmation']
    if successful:
        if successful != sum(total.values()):
            raise ValueError('Mixed outcomes require per-clock scoring')
        return 'preview'
    return 'not_saved'


def score(rows, profiles, gates, encoded, lines, indices):
    names = list(profiles)
    groups = {h:status(gates[h]) for h in names}
    # The Java playback learns from exactly the same three clips. Only enable
    # its result when it equals the value persisted by the Android learner.
    for h in names:
        learned = next(lines)['melody']
        if groups[h] != 'standard':
            if h in encoded:
                raise ValueError('A blocked enrollment persisted')
            if groups[h] == 'preview' and not (learned or '').startswith(('rise1,','fade1,')):
                raise ValueError('Expected a weaker diagnostic pattern')
        elif not encoded.get(h) or learned != encoded[h]:
            raise ValueError('Melody did not round-trip through the app')
    results = {}
    changes = []
    controls = {}
    for r, index, tracks in zip(rows, indices, lines, strict=True):
        section, key, kind, _, n = index
        if (section,key,kind) != (r['subgroup'],r['id'],r['label']) or len(tracks)!=len(names)+1:
            raise ValueError('Query order changed')
        generic = tracks[0]
        negative = kind == 'control'
        targets = [] if negative else timed_replay.targets(kind,r['intervals_ms'],n)
        eligible = [h for h in names if groups[h] != 'not_saved']
        for h in (eligible if negative else r['profiles']):
            matched, base, motif = tracks[1+names.index(h)]
            if base != generic or (not matched and base != motif):
                raise ValueError('Unexpected change without matching the melody')
            decision = groups[h]
            after = generic if decision == 'not_saved' else motif
            released = motif if decision == 'standard' else generic
            if negative:
                controls.setdefault(decision,Counter()).update(
                    trials=1, generic_requests=int(bool(generic)), released_requests=int(bool(released)),
                    proposed_requests=int(bool(after)), extra_if_allowed=int(not generic and bool(after)),
                    released_trace_changes=int(generic!=released),
                    proposed_trace_changes=int(generic!=after), motif_hits=int(bool(matched)))
            else:
                for group in ('all',decision,'scene_'+section):
                    counters = results.setdefault(group, {})
                    for key_name, trace in (('generic',generic),('released',released),('with_previews',after)):
                        metrics,_,_ = timed_replay.score_trace(targets,n,trace)
                        counters.setdefault(key_name,Counter()).update(metrics)
            if after != generic:
                changes.append(dict(profile=h, source=key, gate=decision, control=negative,
                                    first_match_ms=matched, baseline=generic, released=released, with_previews=after))
    return dict(eligibility=Counter(groups.values()), paired=results, controls=controls,
                changed=changes, selection_sha256=LOCK,
                unit='Distinct creator-linked WAV x profile. Multiple profiles can share a WAV.',
                interpretation='Only standard melodies were actually saved. Preview checks include simulated '
                               'visual confirmation. With_previews is counterfactual. No embedding profile.')


def run(folder, downloads, model, inputs, profiles, gates, encoded):
    import numpy as np
    rows = sources(profiles) + [r for r in home33_replay.sources() if r['label']=='control']
    tools = replay.audio_tools()

    def audio():
        for r in rows:
            pcm = tools.load_ogg(tools.source_file(downloads,r,False))[0]
            yield r['subgroup'],r['id'],r['label'],'clean',np.pad(pcm,(16000,16000))

    lessons = [r for r in inputs if r[1]!='3']
    if len(lessons) != 3*len(profiles):
        raise ValueError('Unexpected number of lessons')
    binary = folder/'separate.bin'
    indices = replay.prepare(model,[lessons,audio()],binary)[len(lessons):]
    lines = replay.java_replay(binary,len(profiles),melody_only=True)
    return score(rows,profiles,gates,encoded,lines,indices)
