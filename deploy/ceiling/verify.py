"""Check completeness before interpreting a measured negative result."""
import math

NS = 10**6
VERSION = {64: 0x425205, 256: 0x425205, 512: 0x425206, 1000: 0x425207}


def require(test, reason):
    if not test:
        raise ValueError(reason)


def percentile(values, p):
    return sorted(values)[math.ceil(len(values)*p/100)-1]


def budgets(row, cpus, acknowledgements):
    breaches = []
    if row['cpuNs'] >= .70 * row['wallNs'] * cpus:
        breaches.append('processCpu')
    if not row['windows'] or percentile([w[2] for w in row['windows']], 99) > 35*NS:
        breaches.append('ownerBusy')
    if row['render']['p95'] > 200:
        breaches.append('renderAge')
    if acknowledgements:
        for p, ms in ((95, 150), (99, 300)):
            if percentile(acknowledgements, p) > ms*NS:
                breaches.append(f'editP{p}')
    return breaches


def verify(events, players, hz, seconds=15):
    edits = {15:11, 60:55}[seconds]
    require([tag for tag, _ in events] ==
            ['ready']+['sample']*(12+seconds)+['verified', 'profile', 'stopped'], 'event sequence')
    start = events[0][1]
    require((start['players'], start['version'], start['hz'], start['seed']) ==
            (players, VERSION[players], hz, 42), 'workload')
    require(len(start['joinNs']) == players and min(start['joinNs']) > 0 and
            start['cpus'] >= 4 and start['idleCheckpointNs'] > 0, 'admission')
    breaches = {}
    if percentile(start['joinNs'], 95) > 5000*NS:
        breaches['admission'] = ['joinP95']
    totals = [0]*players
    quiet = [0]*players
    receipts = [0]*8
    acknowledgements, windows = [], []
    cpu = wall = received = flushed = storage = 0
    for sec, (_, row) in enumerate(events[1:-3], -12):
        require(row['second'] == sec and row['wallNs'] > 0, 'timeline')
        require(row['dispatch']['n'] == players*hz, 'offers')
        require(len(row['updates']) == players and all(0 <= v <= hz for v in row['updates']), 'receivers')
        require(all(len(w) == 13 and w[0] > 0 and min(w) >= 0 for w in row['windows']), 'owner')
        if sec < 0:
            continue
        for name in ('age', 'render', 'dispatch'):
            h = row[name]
            require(h['n'] == players*hz and 0 <= h['p50'] <= h['p95'] <= h['p99']
                    <= math.ceil(h['max']), 'histogram')
        require(len(row['receipts']) == 8 and all(a <= b <= edits for a, b in zip(receipts, row['receipts'])),
                'receipt order')
        receipts = row['receipts']
        acknowledgements.extend(row['ackNs'])
        require(sum(receipts) <= len(acknowledgements) <= sum(receipts)+8, 'receipt count')
        totals = [a+b for a, b in zip(totals, row['updates'])]
        received += row['received']
        flushed += row['flushed']
        storage += row['storageNs']
        windows.extend(row['windows'])
        cpu += row['cpuNs']
        wall += row['wallNs']
        quiet = [count+1 if v == 0 else 0 for count, v in zip(quiet, row['updates'])]
        hits = budgets(row, start['cpus'], acknowledgements)
        if max(quiet) >= 3:
            hits.append('silentNeighbor')
        if row['received'] < players*hz*.90:
            hits.append('moveDelivery')
        if hits:
            breaches[str(sec)] = hits
    result, profile, stop = (e[1] for e in events[-3:])
    require(receipts == [edits]*8 and len(acknowledgements) == edits*8 and min(acknowledgements) > 0
            and sum(result['edits'].values()) == edits*8, 'edits')
    require(result['players'] == players and storage > 0 and result['checkpointNs'] > 0
            and stop['sessions'] == 0, 'checkpoint/drain')
    require(profile and min(profile.values()) > 0 and windows and sum(w[1] for w in windows) > 0, 'profile')
    require(min(totals) > 0 and received >= players and flushed >= players, 'activity')
    return dict(status='breached' if breaches else 'within', first=next(iter(breaches), None),
                breaches=breaches, cpuCores=cpu/wall, ownerCores=sum(w[1] for w in windows)/sum(w[0] for w in windows),
                busyP99Ms=percentile([w[2] for w in windows], 99)/NS, skipped=sum(w[4] for w in windows),
                minPeerUpdates=min(totals), received=received, flushed=flushed,
                ackMs=[percentile(acknowledgements, p)/NS for p in (50, 95, 99)])
