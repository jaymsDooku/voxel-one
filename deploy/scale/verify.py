"""Replay the hosted scale gate from public structured traces alone."""
from collections import Counter
import json
from pathlib import Path
import re
import sys

from plan import plan

HZ = 8
N = 250


def require(condition, why):
    if not condition:
        raise ValueError(why)


def integer(x, low=0):
    return type(x) is int and x >= low


def hexdigest(value):
    return re.fullmatch('[0-9a-f]{64}', value)


def histogram(data, expected, limit):
    require(isinstance(data, dict), 'missing histogram')
    result = Counter()
    for key, count in data.items():
        require(str(int(key)) == key and 0 <= int(key) <= limit and integer(count, 1), 'bucket')
        result[int(key)] = count
    require(result.total() == expected, 'histogram count')
    return result


def percentiles(h):
    result = {'count': h.total()}
    cumulative = 0
    for edge in sorted(h):
        cumulative += h[edge]
        for pct in (50, 95, 99):
            if cumulative*100 >= result['count']*pct:
                result.setdefault(f'p{pct}', edge)
    return dict(result, max=max(h))


def summarize(worlds):
    pooled = Counter()
    per = {}
    for world, h in worlds.items():
        pooled.update(h)
        per[world] = percentiles(h)
    worst = {}
    for key in ('p50', 'p95', 'p99', 'max'):
        i = max(per, key=lambda w: per[w][key])
        worst[key] = {'world': i, 'value': per[i][key]}
    return dict(pooled=percentiles(pooled), worst=worst, worlds=per)


def network(records):
    for d in records:
        require(integer(d['up'], 1) and integer(d['down'], 1)
                and integer(d['lagUs']) and d['lagUs'] <= 2000000, 'relay')
    return {'up': sum(d['up'] for d in records), 'down': sum(d['down'] for d in records),
            'lagUs': max(d['lagUs'] for d in records)}


def admission(data, i, restoring):
    require(data['players'] == N and data['seed'] == 42+i
            and data['names'] == [f'scale{i}p{j}' for j in range(N)], 'client assignment')
    starts, ends, lookup = (data[k] for k in ('attempts', 'ready', 'lookupUs'))
    require(len(starts) == len(ends) == len(lookup) == N and all(map(integer, lookup)), 'join count')
    elapsed = data['elapsedMs']
    require(integer(elapsed, 1), 'elapsed')
    for j, (a, b) in enumerate(zip(starts, ends)):
        require(integer(a) and integer(b) and a < b <= elapsed
                and (not restoring or a >= j*180), 'join schedule')
    # Closed-open intervals at millisecond resolution.
    concurrent = 0
    for _, delta in sorted([(a, 1) for a in starts]+[(b, -1) for b in ends]):
        concurrent += delta
        require(0 <= concurrent <= 4, 'login concurrency')
    return dict(loginMs=Counter(b-a for a, b in zip(starts, ends)), lookupUs=Counter(lookup),
                metrics=dict(elapsedMs=elapsed, spreadMs=max(starts)-min(starts),
                             network=network([data['network']])))


def clock(rows):
    first = rows[0]
    last = first['mono']
    for r in rows:
        require(integer(r['utc']) and integer(r['mono'], last)
                and abs((r['utc']-first['utc'])-(r['mono']-first['mono'])) <= 500, 'clock')
        last = r['mono']


def world(rows, i, phase, epoch, steady, finish, require_prime=True, packed=False):
    restoring = phase == 'restore'
    counted = phase in ('victim', 'survivor')
    clock(rows)
    launched, joined, start, *samples, verified, saved, last = rows
    terminal = 'armed' if phase == 'victim' else 'stopped'
    require([r['event'] for r in rows] == ['launched', 'interactive', 'start'] +
            ['sample']*len(samples)+['verified', 'checkpoint', terminal], 'event sequence')
    launch = launched['data']
    require(launch['fallback'] == (-1 if restoring else 42+i) and integer(launch['us'], 1), 'launch')
    result = admission(joined['data'], i, restoring)
    require(joined['mono']-launched['mono'] >= joined['data']['elapsedMs']-5, 'admission before launch')
    config = start['data']
    # The recorded pilot predates continuous alignment and has no prime field.
    packed = packed or 'editOffsetMs' in config
    if require_prime or 'prime' in config:
        prime = config.get('prime', {})
        require(integer(prime.get('ticks'), (13 if packed or phase == 'preflight' else 3)*HZ)
                and prime['ticks'] <= (24 if packed else 14)*HZ and integer(prime.get('flushedMoves'), N)
                and type(prime.get('oldestWireTick')) is int
                and -3*HZ <= prime['oldestWireTick'] < 0, 'alignment freshness')
    if packed:
        require(config.get('editOffsetMs') == (125, 500, 750)[i%3], 'edit schedule')
    begin = config['begin']
    require(integer(begin) and config['hz'] == HZ and abs(start['utc']-begin) <= 500
            and config['windows'] == len(samples) and samples, 'windows')
    end = begin+10000*len(samples)
    if counted:
        require(begin <= epoch-30000 and (epoch-begin)%10000 == 0
                and end == (steady+10000 if phase == 'victim' else finish), 'steady coverage')
    elif restoring:
        require(end == finish and begin <= finish-60000, 'recovery tail')
    else:
        require(len(samples) == 3, 'preflight')
    traffic = []
    prev = [0]*8
    for w, row in enumerate(samples, 1):
        d = row['data']
        due = begin+w*10000
        require(abs(row['utc']-due) <= 1000
                and abs(row['mono']-start['mono']-10000*w) <= 1000, 'cadence')
        require(d['players'] == N and d['errors'] == 0 and d['minMovePoll'] == 10*HZ
                and 4*HZ <= d['minPeer'] <= 10*HZ and 0 <= d['lagMs'] <= 1000, 'activity')
        receipts = d['receipts']
        target = 0 if restoring else min(w*10, len(samples)*10-3)
        require(len(receipts) == 8 and all(integer(x, p) and target-3 <= x <= target
                for x, p in zip(receipts, prev)), 'receipts')
        prev = receipts
        network([d['network']])
        if epoch < due <= steady and counted:
            traffic.append(d['network'])
    require(prev == [target]*8, 'unfinished')
    d = verified['data']
    require((d['inventories'], d['cells'], d['drops']) == (N, 8, 0), 'save state')
    seconds = (steady-epoch)//1000 if counted else 0
    result['editsMs'] = histogram(d['edits'], 8*seconds, 3000)
    result['dispatchMs'] = histogram(d['dispatch'], N*HZ*seconds, 1001)
    check = saved['data']
    require(check['sessions'] == N and integer(check['us'], 1) and integer(check['bytes'], 1)
            and last['data']['sessions'] == (N if phase == 'victim' else 0), 'persistence')
    result['metrics'].update(launchUs=launch['us'], checkpoint=check, begin=begin,
                             minPeer=min(r['data']['minPeer'] for r in samples))
    if counted:
        result['metrics']['steadyNetwork'] = network(traffic)
    return result


def usage(rows, start, end, epoch, steady):
    readings = [r for r in rows if r['event'] == 'usage']
    require(readings and readings[0]['utc'] <= start+10000 and readings[-1]['utc'] >= end-10000,
            'missing resources')
    peaks = {}
    for key in ('threads', 'rssKiB'):
        values = [r['data'][key] for r in readings]
        require(all(map(integer, values)) and max(values) > 0, 'resources')
        peaks[key] = max(values)
    for a, b in zip(readings, readings[1:]):
        require(0 < b['mono']-a['mono'] <= 10000 and b['data']['cpuMs'] >= a['data']['cpuMs'],
                'resource cadence')
    peaks['cpuMs'] = readings[-1]['data']['cpuMs']
    window = [r for r in readings if epoch <= r['utc'] <= steady]
    if len(window) >= 2:
        cpu = window[-1]['data']['cpuMs']-window[0]['data']['cpuMs']
        elapsed = window[-1]['mono']-window[0]['mono']
        peaks.update(steadyCores=round(cpu/elapsed, 3), observedMs=elapsed)
    return peaks


def verify(traces, mode, epoch, run, attempt, head):
    roles, steady, finish, _ = plan(mode, epoch)
    if mode == 'trial':
        roles['capacity'] = roles['standby']
    require(set(traces) == set(roles), 'missing role')
    hosts = set()
    active = {}
    restored = {}
    resources = {}
    phases = {'capacity': 'preflight', 'standby': 'preflight', '0': 'victim'}
    for role, ids in roles.items():
        rows = traces[role]
        phase = phases.get(role, 'survivor')
        cold = mode == 'trial' and role == 'standby'
        markers = [r for r in rows if 'id' not in r and r['event'] != 'usage']
        clock(markers)
        events = ['source'] + {'victim': ['killed', 'saved'], 'survivor': ['complete'],
                              'preflight': ['waiting', 'resume', 'received', 'complete']}[phase]
        if role == 'capacity':
            events = ['source', 'complete']
        if cold:
            events.remove('waiting')
        require([r['event'] for r in markers] == events and rows[0] == markers[0]
                and rows[-1] == markers[-1], 'supervision')
        host = markers[0]['data']['host']
        require(hexdigest(host) and host not in hosts, 'runner identity')
        hosts.add(host)
        require(markers[0]['data'] == dict(role=role, mode=mode, epoch=epoch, run=run,
                attempt=attempt, head=head, host=host), 'source')
        phases_here = [(phase, ids, rows[1:rows.index(markers[1])], markers[0], markers[1])]
        if role == 'standby':
            resume, received, complete = markers[-3:]
            if cold:
                phases_here = []
                waiting = markers[0]
                require(waiting['utc'] >= steady+9000, 'cold ordering')
            else:
                waiting = markers[1]
                require(waiting['utc'] <= epoch-5000, 'standby readiness')
            require(resume['data']['host'] == host
                    and resume['utc'] >= steady+(9000 if cold else 20000) and rows.index(received) == rows.index(resume)+1
                    and rows.index(resume) == rows.index(waiting)+1, 'standby')
            phases_here.append(('restore', roles['0'], rows[rows.index(received)+1:-1], received, complete))
        if role == '0':
            _, killed, saved = markers
            require(killed['data']['status'] == -9 and steady+9000 <= killed['utc'] <= steady+20000
                    and rows[-2] == killed, 'unproven kill')
        for label, indices, batch, first, last in phases_here:
            key = role if label != 'restore' else label
            resources[key] = usage(batch, first['utc'], last['utc'], epoch, steady)
            supervisor = [r for r in batch if r['event'] == 'usage']
            clock([first]+supervisor+[last])
            java = [r for r in batch if r['event'] != 'usage']
            provision = java[0]
            require(provision['event'] == 'provision' and provision['data']['phase'] == label
                    and integer(provision['data']['us'], 1) and first['utc'] <= provision['utc']
                    and provision['utc']-first['utc'] >= provision['data']['us']//1000-500,
                    'provision')
            resources[key]['provisionUs'] = provision['data']['us']
            require(set(r['id'] for r in java) == {f'scale{i}' for i in indices}, 'world set')
            for i in indices:
                stream = [r for r in java[1:] if r['id'] == f'scale{i}']
                clock([provision]+stream)
                require(stream[-1]['utc'] <= last['utc']+100 and
                        (label != 'victim' or last['utc']-stream[-1]['utc'] <= 2000), 'barrier')
                result = world(stream, i, label, epoch, steady, finish, mode != 'pilot',
                               mode in ('warm-pilot', 'warm'))
                if label == 'restore':
                    restored[i] = result
                elif label != 'preflight':
                    active[i] = result
    if mode == 'trial':
        require(traces['capacity'][-1]['utc'] <= min(traces[r][0]['utc'] for r in roles if r.isdigit())+500
                and traces['standby'][0]['utc'] >= saved['utc']-500, 'capacity order')
    checks = saved['data']['checks']
    expected = {str(i) for i in roles['0']}
    require(set(checks) == expected and len(set(checks.values())) == len(expected)
            and all(map(hexdigest, checks.values())) and received['data']['checks'] == checks
            and saved['utc'] <= received['utc']+500, 'snapshot mismatch')
    recovery = max(r['metrics']['begin'] for r in restored.values())-killed['utc']
    require(0 < recovery <= (480000 if mode == 'trial' else 240000), 'recovery budget')
    result = dict(mode=mode, epoch=epoch, steadyEnd=steady, finish=finish, run=run, attempt=attempt,
                  head=head, sessions=N*len(active), hz=HZ, recoveryMs=recovery,
                  handoffMs=received['utc']-killed['utc'], resources=resources)
    for label, group in [('active', active), ('restored', restored)]:
        result[label] = {'metrics': {i: r['metrics'] for i, r in group.items()}}
        for field in ('editsMs', 'dispatchMs', 'loginMs', 'lookupUs'):
            if label == 'active' or field in ('loginMs', 'lookupUs'):
                result[label][field] = summarize({i: r[field] for i, r in group.items()})
    result['steadyNetwork'] = network([r['metrics']['steadyNetwork'] for r in active.values()])
    result['reconnectNetwork'] = network([r['metrics']['network'] for r in restored.values()])
    return result


def unique(pairs):
    require(len(pairs) == len(dict(pairs)), 'duplicate key')
    return dict(pairs)


if __name__ == '__main__':
    folder, mode, epoch, run, attempt, head = sys.argv[1:]
    traces = {}
    for path in Path(folder).rglob('*.jsonl'):
        require(path.stem not in traces, 'duplicate trace')
        traces[path.stem] = [json.loads(line, object_pairs_hook=unique)
                             for line in path.read_text().splitlines()]
    print(json.dumps(verify(traces, mode, int(epoch), run, attempt, head), sort_keys=True, indent=2))
