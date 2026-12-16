"""Audit NET-20 attempt 1, keeping the two incomplete trials outside the success path."""
import hashlib
import json
import math
from pathlib import Path

from summarize import analyze, load, windows
from verify import NS, VERSION, budgets, percentile, require, verify

PILOT = '37fe61203c2ccdce906f798b7ce331b88d72db4b'
TRIAL = '45514f04e4a5b4851a13303e6b470e6f054b4f67'
ROOT = Path(__file__).parent/'evidence'


def owner(rows):
    for row in rows:
        require(row['windows'] and all(len(w) == 13 and min(w) >= 0 and w[0] > 0
                for w in row['windows']), 'invalid owner windows')
    samples = [w for row in rows for w in row['windows']]
    require(sum(w[1] for w in samples) > 0, 'missing owner CPU')
    return dict(windows(rows), cores=sum(w[1] for w in samples)/sum(w[0] for w in samples))


def partial(report):
    """Only the measured receipt assertion at this revision can take this path."""
    require(report['sha'] == TRIAL and (report['players'], report['hz'], report['seconds'])
            == (1000, 20, 60), 'unexpected workload')
    require((report['status'], report['exit'], report['reason']) == ('invalid', 1, 1)
            and report['sourceLines'] == [101, 122, 179, 193, 221, 229]
            and not report['resources'].get('guard'), 'unexpected termination')
    events = report['events']
    try:
        verify(events, 1000, 20, 60)
    except ValueError:
        pass
    else:
        raise ValueError('incomplete trial passed normal verification')
    rows = [d for tag, d in events if tag == 'sample']
    require(12 <= len(rows) < 72 and [k for k, _ in events] ==
            ['ready']+['sample']*len(rows)+['failure', 'profile'], 'incomplete trace')
    ready, failure, profile = [events[i][1] for i in (0, -2, -1)]
    require((ready['players'], ready['hz'], ready['version'], ready['seed'], ready['cpus'])
            == (1000, 20, VERSION[1000], 42, 4) and len(ready['joinNs']) == 1000
            and min(ready['joinNs']) > 0 and ready['idleCheckpointNs'] > 0, 'admission')
    require(failure['players'] == 1000 and failure['rejected'] and not any(failure['rejected'].values())
            and failure['received'] >= sum(r['received'] for r in rows), 'unexplained failure')
    require(profile and all(type(v) is int and v > 0 for v in profile.values()), 'profile')
    evidence = dict(status='invalid', reason='receipt deadline', scoredSeconds=len(rows)-12,
                    terminalOwner=owner([failure['owner']]), samples=profile)
    hits = {}
    if percentile(ready['joinNs'], 95) > 5000*NS:
        hits['admission'] = ['joinP95']
    ack = []
    receipts = [0]*8
    quiet = [0]*1000
    for sec, r in enumerate(rows, -12):
        require(r['second'] == sec and min(r['cpuNs'], r['wallNs'], r['flushed'], r['received'],
                r['network']['up'], r['network']['down']) > 0, 'missing activity')
        require(len(r['updates']) == 1000 and all(0 <= n <= 20 for n in r['updates']), 'peer polls')
        for key in ('dispatch', 'render', 'age'):
            h = r[key]
            if sec < 0 and key != 'dispatch':
                require(h == {'n':0}, 'unexpected playback')
            else:
                require(h['n'] == 20000 and 0 <= h['p50'] <= h['p95'] <= h['p99']
                        <= math.ceil(h['max']), 'missing samples')
        if sec < 0:
            require(not r['ackNs'] and r['receipts'] == [0]*8 and not any(r['updates']), 'warmup')
            if sec == -12:
                # Only these three limits are observable in a warmup sample.
                warm = []
                if r['cpuNs'] >= .70*4*r['wallNs']:
                    warm.append('processCpu')
                if percentile([w[2] for w in r['windows']], 99) > 35*NS:
                    warm.append('ownerBusy')
                if r['received'] < 18000:
                    warm.append('moveDelivery')
                evidence['initialWarmupSignals'] = warm
            continue
        ack.extend(r['ackNs'])
        require(len(r['receipts']) == 8 and all(a <= b <= min(sec+1, 55)
                for a, b in zip(receipts, r['receipts'])) and all(v > 0 for v in r['ackNs']),
                'receipt progress')
        receipts = r['receipts']
        require(sum(receipts) <= len(ack) <= sum(receipts)+8, 'ack count')
        quiet = [a+1 if b == 0 else 0 for a, b in zip(quiet, r['updates'])]
        reasons = budgets(r, 4, ack)
        if max(quiet) >= 3:
            reasons.append('silentNeighbor')
        if r['received'] < 18000:
            reasons.append('moveDelivery')
        if reasons:
            hits[str(sec)] = reasons
    evidence['warmupOwner'] = owner(rows[:12])
    if rows[12:]:
        evidence['scoredOwner'] = owner(rows[12:])
    return dict(evidence, first=next(iter(hits), None), breaches=hits)


def replay(run, sha, matrix):
    directory = ROOT/run
    checks = dict(line.split()[::-1] for line in (directory/'SHA256SUMS').read_text().splitlines())
    expected = {f'ceiling-1-{n}-{hz}-{i}': (n, hz) for n, hz, i in matrix}
    require(set(checks) == {name+'.json.gz' for name in expected}, 'missing checksums')
    for name, digest in checks.items():
        require(hashlib.sha256((directory/name).read_bytes()).hexdigest() == digest, 'digest')
    for name, report in load(directory, sha):
        n, hz = expected.pop(name)
        require((report['players'], report['hz'], report['seconds']) ==
                (n, hz, 15 if sha == PILOT else 60), 'mislabeled trial')
        summary = partial(report) if (n, hz) == (1000, 20) else analyze(report)
        print(run, name, json.dumps(summary))
    require(not expected, 'missing trial')


if __name__ == '__main__':
    replay('49920757135', PILOT, [(256, 20, 1)])
    replay('49921341306', TRIAL, [(n, hz, i) for n in (256, 512, 1000)
                                 for hz in (8, 20) for i in (1, 2)])
