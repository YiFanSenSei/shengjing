"""Development-only comparison of visitor request rules with and without the learned gate."""
from pathlib import Path
import tempfile

import visit_blind as report


def compare():
    rows = report.cases()
    sources = [report.CORE/'VisitIntent.java', report.HERE/'VisitBlind.java']
    normal = report.run(rows, [*sources, report.CORE/'VisitIntentWeights.java'])
    # Keep the production parser and normalization exactly the same. Only replace
    # the final learned precondition with a passing score in temporary classes.
    with tempfile.TemporaryDirectory() as directory:
        stub = Path(directory)/'VisitIntentWeights.java'
        stub.write_text('package org.shengjing.core; final class VisitIntentWeights {\n'
                        '    static int score(String request) { return 0; }\n'
                        '}\n', encoding='utf8')
        rules = report.run(rows, [*sources, stub])
    if any(a is not None and a != b for a,b in zip(normal, rules, strict=True)):
        raise AssertionError('The learned gate may decline a draft but should never alter its slots.')
    for label, output in [('rules', rules), ('rules + learned gate', normal)]:
        result = report.score(rows,output,{})
        p, n = result['positives'],result['negatives']
        print(label,'complete',p['complete_plan'],'/',p['cases'],
              'rejected',n['correct_rejections'],'/',n['cases'])
    print('Changed one-based JSON file lines',
          [i for i,(a,b) in enumerate(zip(normal,rules,strict=True),2) if a != b])


if __name__ == '__main__':
    compare()
