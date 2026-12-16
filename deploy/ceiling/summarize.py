"""Recheck downloaded JSON and compare cadence, save overlap and owner headroom."""
from collections import Counter
import gzip
import json
from pathlib import Path
import sys

from verify import NS, percentile, require, verify


def timings(values):
    return [round(percentile(values, p)/NS, 2) for p in (50, 95, 99)]


def windows(rows):
    samples = [w for row in rows for w in row['windows']]
    if not samples:
        return {}
    return dict(count=len(samples), skipped=sum(w[4] for w in samples),
                **{name: timings([w[index] for w in samples])
                   for index, name in [(0, 'wall'), (1, 'cpu'), (2, 'busy'), (6, 'commandAge'),
                                       (7, 'refresh'), (12, 'plan')]})


def analyze(report):
    require(report['exit'] == 0 and report['status'] in ('within', 'breached'), 'incomplete run')
    events = report['events']
    actual = verify(events, report['players'], report['hz'], report['seconds'])
    require(all(report[k] == v for k, v in actual.items()), 'inconsistent summary')
    ready, final, profile = [events[i][1] for i in (0, -3, -2)]
    roles = Counter()
    for site, count in profile.items():
        roles[site.split('.')[0]] += count
    rows = [row for k, row in events if k == 'sample' and row['second'] >= 0]
    saving = [row for row in rows if row['storageNs'] or row['captureNs']]
    normal = [row for row in rows if not row['storageNs'] and not row['captureNs']]
    breaches = actual.pop('breaches')
    actual.update(players=report['players'], hz=report['hz'],
                  ties=breaches.get(actual['first'], []),
                  occurrences=Counter(reason for reasons in breaches.values() for reason in reasons),
                  roles=roles, top=Counter(profile).most_common(8),
                  joinMs=timings(ready['joinNs']),
                  idleMs=ready['idleCheckpointNs']/NS, checkpointMs=final['checkpointNs']/NS,
                  savingSeconds=[r['second'] for r in saving],
                  saves=sum(row['saves'] for row in rows),
                  saveWindows=windows(saving), otherWindows=windows(normal),
                  medianSecondP95Ms={k:percentile([r[k]['p95'] for r in rows], 50)
                                     for k in ('age', 'render', 'dispatch')},
                  maxQueueMs=max(r['queueNs'] for r in rows)/NS,
                  maxWriteMs=max(r['writeNs'] for r in rows)/NS,
                  maxRelayMs=max(r['network']['lagUs'] for r in rows)/1000,
                  gcMs=sum(r['gcMs'] for r in rows))
    return actual


def load(directory, sha):
    paths = sorted(directory.rglob('ceiling*.json')) + sorted(directory.rglob('ceiling*.json.gz'))
    require(paths, 'missing artifacts')
    for path in paths:
        data = path.read_bytes()
        if path.suffix == '.gz':
            data = gzip.decompress(data)
        result = json.loads(data)
        require(result['sha'] == sha, 'wrong revision')
        name = path.name.removesuffix('.gz').removesuffix('.json')
        yield path.parent.name if name == 'ceiling' else name, result


if __name__ == '__main__':
    for label, result in load(Path(sys.argv[1]), sys.argv[2]):
        print(label, json.dumps(analyze(result)))
