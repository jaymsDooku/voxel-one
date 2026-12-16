"""Fail closed on partial traces or a fleet assembled from different runs."""
import argparse
import json
from pathlib import Path
import re
from run import schedule


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


class Trace:
    def __init__(self, events, role, expected):
        require(all(a['utc'] <= b['utc'] for a, b in zip(events, events[1:])), 'UTC reversal')
        self.events = iter(events)
        source = self.take('source')['data']
        require(source['role'] == role and all(source[k] == v for k, v in expected.items()), 'wrong source')
        self.host = source['host']
        self.start = source['runnerStart']
        require(re.fullmatch('[0-9a-f]{64}', self.host) and 0 < self.start <= events[0]['utc'], 'host')
        self.minutes = (events[-1]['utc'] - self.start) / 60000

    def take(self, name):
        event = next(self.events, None)
        require(event and event['event'] == name, 'expected '+name)
        return event

    def lifetime(self, shard, restore):
        boot = self.take('boot')
        require(boot['data']['restore'] is restore, 'wrong lifetime')

        def read(name):
            e = self.take(name)
            require(e['id'] == boot['id'] == f'fleet{shard}', 'wrong world')
            require(abs(e['utc']-boot['utc'] - (e['mono']-boot['mono'])) <= 1500, 'clock drift')
            return e

        join = read('interactive')
        j = join['data']
        require(j['players'] == 125 and j['seed'] == 42+shard, 'admission')
        require(j['names'] == [f'fleet{shard}p{i}' for i in range(125)], 'account namespace')
        attempts, ready = j['attempts'], j['ready']
        require(len(attempts) == len(ready) == 125 and
                all(0 <= a < b <= join['mono'] for a, b in zip(attempts, ready)), 'join timings')
        if restore:
            require(max(attempts)-min(attempts) >= 20000 and
                    len({a//1000 for a in attempts}) >= 19 and
                    max(sum(t <= a < t+1000 for a in attempts) for t in attempts) <= 12, 'jitter')
        start = read('start')
        require(start['utc']-join['utc'] <= 1000, 'idle after join')
        windows = start['data']['windows']
        require(0 < windows <= 1500, 'duration')
        receipts = [0]*8
        for i in range(1, windows+1):
            sample = read('sample')
            d = sample['data']
            require(abs(sample['mono']-start['mono']-10000*i) <= 1000, 'sample gap')
            require(d['players'] == 125 and d['errors'] == 0 and 0 <= d['lagMs'] <= 1000 and
                    d['minMovePoll'] == 200 and 100 <= d['minPeer'] <= 200, 'inactive client')
            counts = d['receipts']
            require(len(counts) == 8 and all(a <= b <= i*10 and b >= (0 if restore else i*10-3)
                    for a, b in zip(receipts, counts)), 'missing edits')
            require(d['dispatchMs']['n'] == 25000*i and d['receiptMs']['n'] == sum(counts), 'latency coverage')
            receipts = counts
        require(receipts == [0 if restore else windows*10-3]*8, 'receipt total')
        drain = read('drain')
        require(drain['data'] == dict(inventories=125, cells=8, drops=0) and
                drain['utc']-sample['utc'] <= 1000, 'save validation')
        stopped = read('stopped')
        require(stopped['data']['sessions'] == 0, 'drain')
        return start, sample, drain, stopped, join

    def done(self):
        require(next(self.events, None) is None, 'trailing events')


def verify(traces, expected):
    epoch = expected['epoch']
    full = expected['mode'] == 'trial'
    n = 8 if full else 1
    steady, finish = schedule(expected['mode'], epoch)
    warm = 600000 if full else 10000
    roles = ['standby'] + list(map(str, range(n)))
    require(sorted(traces) == sorted(roles), 'missing or duplicate shard')
    jobs = {r: Trace(traces[r], r, expected) for r in roles}
    require(len(set(t.host for t in jobs.values())) == n+1, 'shared runner')
    spare = jobs['standby']
    spare.lifetime(8, False)
    require(spare.take('waiting')['utc'] < epoch-5000, 'late standby')
    recovery = []
    previous = steady
    for i in range(n):
        job = jobs[str(i)]
        start, sample, drain, stopped, _ = job.lifetime(i, False)
        require(start['utc']+warm <= epoch-5000 and sample['utc'] >= steady+5000 and
                sample['mono']-start['mono'] >= warm+steady-epoch+10000, 'short overlap')
        require(steady+5000+180000*i <= drain['utc'] <= steady+17000+180000*i and
                previous+3000 <= drain['utc'], 'rolling overlap')
        saved = job.take('saved')
        target = spare if i == 0 else job
        received = target.take('received')
        checksum = saved['data']['checksum']
        require(saved['utc'] <= received['utc'] and re.fullmatch('[0-9a-f]{64}', checksum) and
                received['data']['checksum'] == checksum, 'transfer mismatch')
        resumed, last, _, _, joined = target.lifetime(i, True)
        require(last['utc'] >= finish and resumed['utc'] < finish, 'short restored play')
        previous = resumed['utc']
        elapsed = previous-drain['utc']
        require(0 < elapsed <= 180000, 'recovery timeout')
        timings = joined['data']
        latencies = sorted(b-a for a, b in zip(timings['attempts'], timings['ready']))
        recovery.append(dict(world=i, recoveryMs=elapsed, drainMs=stopped['utc']-drain['utc'],
                             handoffMs=received['utc']-saved['utc'], checksum=checksum,
                             interactiveMs=dict(p50=latencies[62], p95=latencies[118],
                                                p99=latencies[123], maximum=latencies[-1]),
                             dispatchMs=sample['data']['dispatchMs'], receiptMs=sample['data']['receiptMs'],
                             joinSpanMs=max(joined['data']['ready'])))
        target.take('complete')
        job.done()
    spare.done()
    hours = 125*n*(steady-epoch)/3600000
    return dict(worstRecoveryMs=max(r['recoveryMs'] for r in recovery), **expected, players=125*n, steadyPlayerHours=hours, recovery=recovery,
                measuredRunnerMinutes={r: round(t.minutes, 2) for r, t in jobs.items()},
                publicStandardComputeUSDPerActivePlayerHour=0)


if __name__ == '__main__':
    p = argparse.ArgumentParser()
    p.add_argument('folder', type=Path)
    p.add_argument('mode', choices=['smoke', 'trial'])
    p.add_argument('epoch', type=int)
    p.add_argument('run')
    p.add_argument('attempt')
    p.add_argument('head')
    args = vars(p.parse_args())
    paths = list(args.pop('folder').rglob('*.jsonl'))
    require(len(paths) == len({p.stem for p in paths}), 'duplicate traces')
    print(json.dumps(verify({p.stem: [json.loads(s) for s in p.read_text().splitlines()]
                             for p in paths}, args), indent=2))
