"""Compile a standalone page from released aggregates. No model, key or network."""
import argparse
from collections import Counter
import json
from pathlib import Path
from statistics import median

if __package__:
    from . import review_drafts
else:
    import review_drafts

HERE = Path(__file__).resolve().parent
TEMPLATE = HERE/'evidence-template.html'


def read(stem):
    return json.loads((HERE/(stem+'.json')).read_text(encoding='utf8'))


def counts(record):
    return [record['correct'], record['clips'] - record['correct'] - record['silent'], record['silent']]


def historical():
    first, current = [read(name)['history'] for name in ('temporal-results','temporal-f-results')]
    output = {}
    for name, sample in current['first_by_condition'].items():
        test = first['first_by_condition'][name]
        if test['before'] != sample['before']:
            raise ValueError('The baselines differ')
        output[name] = [counts(s) for s in (sample['before'],test['after'],sample['after'])]
    output['all'] = [[sum(v[i][j] for v in output.values()) for j in range(3)] for i in range(3)]
    if output['all'] != [[296,39,187],[307,39,176],[303,39,180]]:
        raise ValueError('Review the narrative when the historical numbers change')
    if (first['recovered_sources'],current['recovered_sources']) != (8,4):
        raise ValueError('Check the number of recordings that gained a correct request')
    return output


def external():
    first = read('home32-first-results')['home32']
    initial = read('home32-final-results')['home32']
    other = read('fs32-results')
    new = read('home33-results')
    if first['passed'] or first['changes'].get('extra_control_as_doorbell') != 1:
        raise ValueError('Missing reason for rejecting the first candidate')
    if ([initial['clips'],len(other['clips']),new['clips']] != [114,27,106]
            or any(not p['passed'] or p['changed_sources'] for p in [initial,other,new])):
        raise ValueError('External panels must be reviewed separately')
    audit = read('split33-audit')
    if audit['second']['creators'] != 106 or audit['second_seen_in_previous_or_first_or_development']:
        raise ValueError('Review source separation')
    rows = {r['id']:r for r in read('home33-sources')}
    data = []
    by_label = {}
    for trace in new['traces']:
        r = rows.pop(trace['id'])
        if trace['before'] != trace['after']:
            raise ValueError('The unchanged-trace description is stale')
        length = round(trace['samples']/16)-2000
        actions = [[t-1000,kind,bool(update)] for kind,update,t in trace['after']]
        requests = [(t,k) for t,k,u in actions if not u]
        label, spans = r['label'],r['intervals_ms']
        # Oven and incoming-call labels are non-target context, not expected alerts.
        if label == 'control':
            verdict = 'extra' if requests else 'quiet'
        elif not requests:
            verdict = 'miss'
        elif requests[0][1] != label:
            verdict = 'wrong'
        else:
            verdict = 'hit' if any(s <= requests[0][0] <= e+2000 for s,e in spans) else 'time'
        data.append(dict(source=r['id'][-6:], group=r['subgroup'], expected=label, length=length,
                         marks=spans, actions=actions, verdict=verdict))
        by_label.setdefault(r['subgroup'],Counter())[verdict] += 1
    if rows or len(data)!=106:
        raise ValueError('Unmatched held-out trace')
    for group, tally in by_label.items():
        record = next(iter(new['strata'][group].values()))['after']
        if (record['clips']!=sum(tally.values()) or record['first_correct']!=tally['hit']+tally['time']
                or record['notified']!=sum(tally.values())-tally['quiet']-tally['miss']):
            raise ValueError('Displayed events disagree with the audited source')
    if ([by_label[k]['hit'] for k in ('door','entry','wake')] != [4,8,1]
            or sum(t['extra'] for t in by_label.values()) != 24):
        raise ValueError('Check the matched interval and non-target counts')
    return sorted(data,key=lambda d:(d['group'], d['source']))


def family():
    r = read('family32-results')['followup']
    pairs = r['paired']['all']
    controls = r['controls']
    if (r['eligibility'] != dict(standard=12,preview=4,not_saved=8)
            or [pairs[x]['first_correct_in_time'] for x in ('generic','released','with_previews')] != [5,6,6]
            or pairs['generic']['files'] != 13 or controls['preview']['extra_if_allowed'] != 1
            or any(c['released_trace_changes'] for c in controls.values())):
        raise ValueError('Review the decision about the weaker melody')
    return dict(eligibility=r['eligibility'], compared=r['changed'])


def collect():
    cases, recorded = review_drafts.load()
    metrics = recorded['metrics']
    outcomes = recorded['results']
    if (metrics['checked_exact'],metrics['local_exact'],metrics['limited'],len(cases))!=(6,0,1,7):
        raise ValueError('Review the plan summary')
    times = [item['request_ms'] for item in outcomes if item['status']=='PLAN']
    if len(times)!=6 or outcomes[-1]['status']!='HTTP_429':
        raise ValueError('Do not count a limited request as a successful one')
    return dict(history=historical(), recordings=external(), family=family(),
                plans=[dict(text=case['text'],scene=case['scene'],active=case['active'],**row)
                       for case,row in zip(cases,outcomes,strict=True)],median_ms=median(times))


def render():
    page = TEMPLATE.read_text(encoding='utf8')
    token = '{"build":"insert-evidence"}'
    if page.count(token)!=1:
        raise ValueError('Check the fixed template')
    payload = json.dumps(collect(),ensure_ascii=False,separators=(',',':'),allow_nan=False)
    return page.replace(token,payload.replace('<',r'\u003c').replace('>',r'\u003e'))


if __name__=='__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output',type=Path)
    path = parser.parse_args().output
    page = render()
    with path.open('x',encoding='utf8',newline='\n') as out:
        out.write(page)
    print('Wrote one self-contained page with 106 trajectories and 7 recorded planning requests.')
