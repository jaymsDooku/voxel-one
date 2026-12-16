import tempfile
from pathlib import Path
import unittest
import zipfile

from run import schedule, transfer
from verify import verify

PLAN = dict(epoch=1000000, mode='trial', run='101', attempt='1', head='a'*40)


def event(kind, utc, **data):
    return dict(event=kind, utc=utc, data=data)


def play(shard, start, seconds, restore):
    events = []

    def add(kind, utc, **data):
        events.append(dict(event(kind, utc, **data), mono=utc-start+50000, id=f'fleet{shard}'))

    add('boot', start-50000, restore=restore)
    add('interactive', start, players=125, seed=42+shard,
        names=[f'fleet{shard}p{i}' for i in range(125)],
        attempts=[i*175 for i in range(125)], ready=[i*175+500 for i in range(125)])
    add('start', start, windows=seconds//10)
    for i in range(1, seconds//10+1):
        receipts = [0 if restore else i*10-3]*8
        add('sample', start+i*10000, players=125, errors=0, minMovePoll=200, minPeer=160,
            lagMs=20, receipts=receipts, dispatchMs=dict(n=i*25000), receiptMs=dict(n=sum(receipts)))
    add('drain', start+seconds*1000, inventories=125, cells=8, drops=0)
    add('stopped', start+seconds*1000+500, sessions=0)
    return events


def fleet():
    t = PLAN['epoch']
    end, finish = schedule('trial', t)
    traces = {}
    for i, role in enumerate(['standby']+list(map(str, range(8)))):
        traces[role] = [event('source', 50000, role=role, host=str(i)*64, runnerStart=1000, **PLAN)]
    traces['standby'] += play(8, 200000, 10, False) + [event('waiting', 220000)]
    for i in range(8):
        outage = end+10000+180000*i
        checksum = str(i)*64
        traces[str(i)] += play(i, t-610000, 7820+180*i, False)+[event('saved', outage+1000, checksum=checksum)]
        target = traces['standby' if not i else str(i)]
        target.append(event('received', outage+2000, checksum=checksum))
        target.extend(play(i, outage+60000, (finish-outage-60000)//1000, True))
        target.append(event('complete', finish+1000))
    return traces


class VerifyTest(unittest.TestCase):
    def test_full_and_invalid(self):
        traces = fleet()
        self.assertEqual(verify(traces, PLAN)['steadyPlayerHours'], 2000)
        zero, spare = traces['0'], traces['standby']
        for obj, key, value in [
                (PLAN, 'epoch', PLAN['epoch']-6000),
                (zero[0]['data'], 'role', '1'),
                (zero[0]['data'], 'attempt', '2'),
                (zero[0]['data'], 'head', 'b'*40),
                (zero[0]['data'], 'run', '100'),
                (zero[10], 'mono', zero[10]['mono']+3000),
                (zero[5]['data'], 'minPeer', 0),
                (zero[5]['data'], 'minMovePoll', 0),
                (zero[5]['data'], 'receipts', [0]*8),
                (zero[2]['data'], 'names', ['shared']*125),
                (spare[0]['data'], 'host', zero[0]['data']['host']),
                (spare[8]['data'], 'checksum', 'f'*64),
                (spare[10]['data'], 'attempts', [0]*125),
                (spare[10], 'event', 'missing'),
                (spare[2]['data'], 'players', 1)]:
            with self.subTest(key=key):
                old = obj[key]
                obj[key] = value
                with self.assertRaises(ValueError):
                    verify(traces, PLAN)
                obj[key] = old
        del zero[4]
        with self.assertRaises(ValueError):
            verify(traces, PLAN)

    def test_overlapping_outages(self):
        traces = fleet()
        # Delay the first recovery until the second drain.
        spare = traces['standby']
        for e in spare[9:]:
            e['utc'] += 120000
        with self.assertRaisesRegex(ValueError, 'rolling overlap'):
            verify(traces, PLAN)

    def test_transfer_rejects_extras(self):
        with tempfile.TemporaryDirectory() as folder:
            bundle = Path(folder)/'trial.zip'
            with zipfile.ZipFile(bundle, 'w') as archive:
                archive.writestr('accounts.db', 'forbidden')
            with self.assertRaises(ValueError):
                transfer(Path(folder), bundle, 'fleet0', True)
