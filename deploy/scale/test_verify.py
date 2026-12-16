from pathlib import Path
import tempfile
import unittest
import zipfile
from run import files, transfer
from plan import plan
from verify import HZ, verify

EPOCH = 500000
ARGS = ('pilot', EPOCH, '7', '1', 'a'*40)
ROLES, STEADY, FINISH, _ = plan('pilot', EPOCH)
CHECKS = {str(i): str(i)*64 for i in range(2)}
NETWORK = dict(up=1000, down=20000, lagUs=1)


def row(event, utc, **data):
    return dict(event=event, utc=utc, mono=utc, data=data)


def packed(phase, begin, windows, delay=70000, assigned=None, seconds=60):
    ids = assigned or ROLES['standby' if phase == 'preflight' else '0']
    end = begin+windows*10000
    victim = phase == 'victim'
    counted = victim or phase == 'survivor'
    restoring = phase == 'restore'
    batch = [dict(row('provision', begin-60000, phase=phase, us=1000), id=f'scale{ids[0]}')]
    for i in ids:
        stream = [
            row('launched', begin-59000, us=100, fallback=-1 if restoring else 42+i),
            row('interactive', begin-5000, players=250, seed=42+i, elapsedMs=50000,
                names=[f'scale{i}p{j}' for j in range(250)], lookupUs=[5]*250, network=NETWORK,
                attempts=[j*200 for j in range(250)], ready=[j*200+150 for j in range(250)]),
            row('start', begin, begin=begin, windows=windows, hz=HZ,
                prime=dict(ticks=14*HZ, flushedMoves=30000, oldestWireTick=-2)),
        ]
        for n in range(1, windows+1):
            stream.append(row('sample', begin+n*10000, players=250, errors=0, minMovePoll=10*HZ,
                              minPeer=7*HZ, lagMs=2, network=NETWORK,
                              receipts=[0 if restoring else min(10*n, 10*windows-3)]*8))
        stream.extend([
            row('verified', end, inventories=250, cells=8, drops=0,
                edits={str(i+1): 8*seconds} if counted else {}, dispatch={'1': 250*seconds*HZ} if counted else {}),
            row('checkpoint', end+10, sessions=250, us=1000, bytes=100),
            row('armed' if victim else 'stopped', end+50, sessions=250 if victim else 0),
        ])
        batch.extend(dict(r, id=f'scale{i}') for r in stream)
    batch.extend(row('usage', t, cpuMs=t, threads=3000, rssKiB=1000)
                 for t in range(begin-delay, end+1, 5000))
    return sorted(batch, key=lambda r: r['utc'])


def traces():
    def source(role, host, t):
        return row('source', t, role=role, host=host*64, mode='pilot', epoch=EPOCH,
                   run='7', attempt='1', head='a'*40)
    return {
        '0': [source('0', 'a', EPOCH-100000), *packed('victim', EPOCH-30000, 10),
              row('killed', STEADY+10100, status=-9), row('saved', STEADY+11000, checks=CHECKS)],
        'standby': [source('standby', 'b', EPOCH-130000), *packed('preflight', EPOCH-60000, 3),
                    row('waiting', EPOCH-29000), row('resume', STEADY+23000, host='b'*64),
                    row('received', STEADY+30000, checks=CHECKS),
                    *packed('restore', STEADY+100000, 21), row('complete', FINISH+1000)],
    }


class Gate(unittest.TestCase):
    def test_success(self):
        report = verify(traces(), *ARGS)
        self.assertEqual(500, report['sessions'])
        self.assertEqual(1, report['active']['editsMs']['pooled']['p50'])
        self.assertEqual(1, report['active']['editsMs']['worst']['p99']['world'])
        roles = plan('trial', EPOCH)[0]
        self.assertEqual(list(range(40)), sum([ids for k, ids in roles.items() if k != 'standby'], []))

    def test_three_world_handoff(self):
        for mode in ('warm-pilot', 'warm'):
            roles, steady, finish, _ = plan(mode, EPOCH)
            seconds = (steady-EPOCH)//1000
            checks = {str(i): str(i)*64 for i in range(3)}
            data = {}

            def source(role, when):
                return row('source', when, role=role, host=f'{int(role) if role.isdigit() else 99:064x}',
                           mode=mode, epoch=EPOCH, run='7', attempt='1', head='a'*40)

            for role, ids in roles.items():
                if role == 'standby':
                    data[role] = [
                        source(role, EPOCH-130000), *packed('preflight', EPOCH-60000, 3, assigned=ids),
                        row('waiting', EPOCH-29000), row('resume', steady+23000, host=f'{99:064x}'),
                        row('received', steady+30000, checks=checks),
                        *packed('restore', steady+100000, 21, assigned=roles['0']),
                        row('complete', finish+1000)]
                elif role == '0':
                    data[role] = [
                        source(role, EPOCH-100000),
                        *packed('victim', EPOCH-30000, seconds//10+4, assigned=ids, seconds=seconds),
                        row('killed', steady+10100, status=-9), row('saved', steady+11000, checks=checks)]
                else:
                    data[role] = [
                        source(role, EPOCH-100000),
                        *packed('survivor', EPOCH-30000, 64, assigned=ids, seconds=seconds),
                        row('complete', finish+1000)]
                for r in data[role]:
                    if r['event'] == 'start':
                        r['data']['editOffsetMs'] = (125, 500, 750)[int(r['id'][5:])%3]

            args = (mode, *ARGS[1:])
            self.assertEqual(2 if mode == 'warm-pilot' else 16, len(data))
            result = verify(data, *args)
            self.assertEqual(750 if mode == 'warm-pilot' else 10000, result['sessions'])
            self.assertEqual({0, 1, 2}, set(result['restored']['metrics']))
            checks.pop('2')
            with self.assertRaisesRegex(ValueError, 'snapshot mismatch'):
                verify(data, *args)
            next(r for r in data['0'] if r['event'] == 'start')['data']['editOffsetMs'] = 0
            with self.assertRaisesRegex(ValueError, 'edit schedule'):
                verify(data, *args)

    def test_cold_spare(self):
        data = traces()
        roles, steady, finish, _ = plan('trial', EPOCH)
        data['0'][0]['data']['mode'] = 'trial'
        data['0'][1:] = [*packed('victim', EPOCH-30000, 34, seconds=300),
                        row('killed', steady+10100, status=-9),
                        row('saved', steady+11000, checks=CHECKS)]
        data['capacity'] = [
            row('source', EPOCH-230000, **dict(data['standby'][0]['data'], role='capacity', host='c'*64, mode='trial')),
            *packed('preflight', EPOCH-160000, 3), row('complete', EPOCH-125000)]
        data['standby'] = [
            row('source', steady+120000, **dict(data['standby'][0]['data'], mode='trial')),
            row('resume', steady+121000, host='b'*64),
            row('received', steady+122000, checks=CHECKS),
            *packed('restore', steady+200000, 35, delay=78000),
            row('complete', finish+1000),
        ]
        for role in map(str, range(1, 20)):
            data[role] = [
                row('source', EPOCH-100000, **dict(data['0'][0]['data'], host=f'{int(role):064x}', role=role)),
                *packed('survivor', EPOCH-30000, 88, assigned=roles[role], seconds=300),
                row('complete', finish+1000),
            ]
        args = ('trial', *ARGS[1:])
        self.assertEqual(10000, verify(data, *args)['sessions'])
        data['standby'][0].update(utc=steady, mono=steady)
        with self.assertRaisesRegex(ValueError, 'cold ordering'):
            verify(data, *args)

    def test_survivors(self):
        data = traces()
        roles, steady, finish, _ = plan('step', EPOCH)
        for role in ('0', 'standby'):
            data[role][0]['data']['mode'] = 'step'
        data['0'][1:-2] = packed('victim', EPOCH-30000, 34, seconds=300)
        for r in data['standby']+data['0']:
            if r['utc'] >= STEADY and r['event'] in ('killed', 'saved', 'received', 'resume', 'complete'):
                r['mono'] = r['utc'] = r['utc']+240000
        cut = next(i for i, r in enumerate(data['standby']) if r['event'] == 'received')
        data['standby'][cut+1:-1] = packed('restore', steady+100000, 21)
        for role in ('1', '2', '3', '4', '5'):
            data[role] = [
                row('source', EPOCH-100000, **dict(data['0'][0]['data'], host=role*64, role=role)),
                *packed('survivor', EPOCH-30000, 64, assigned=roles[role], seconds=300),
                row('complete', finish+1000),
            ]
        args = ('step', *ARGS[1:])
        self.assertEqual(3000, verify(data, *args)['sessions'])
        victim_tail = next(r for r in data['2'] if r['event'] == 'sample' and r['utc'] == finish)
        victim_tail['data']['minMovePoll'] -= 1
        with self.assertRaisesRegex(ValueError, 'activity'):
            verify(data, *args)

    def test_handoff_allowlist(self):
        with tempfile.TemporaryDirectory() as scratch:
            src = Path(scratch)/'source'
            dest = Path(scratch)/'destination'
            archive = Path(scratch)/'handoff.zip'
            for name in files('scale0') + ['accounts.db', 'tls/key', 'private.log']:
                path = src/name
                path.parent.mkdir(exist_ok=True, parents=True)
                path.write_text(name)
            checksum = transfer(src, archive, 'scale0', False)
            self.assertEqual(checksum, transfer(dest, archive, 'scale0', True))
            self.assertEqual(set(files('scale0')),
                             {str(p.relative_to(dest)) for p in dest.rglob('*') if p.is_file()})
            with zipfile.ZipFile(archive, 'a') as z:
                z.writestr('../escape', 'bad')
            with self.assertRaises(ValueError):
                transfer(Path(scratch)/'other', archive, 'scale0', True)

    def test_fail_closed(self):
        def sample(t):
            return next(r for r in t['0'] if r['event'] == 'sample')

        def event(t, name):
            return next(r for r in t['0'] if r['event'] == name)

        cases = {
            'stale before play': lambda t: event(t, 'start')['data']['prime'].update(oldestWireTick=-25),
            'missing role': lambda t: t.pop('0'),
            'duplicate host': lambda t: t['0'][0]['data'].update(host='b'*64),
            'mixed attempts': lambda t: t['0'][0]['data'].update(attempt='2'),
            'missing window': lambda t: t['0'].remove(sample(t)),
            'peer': lambda t: sample(t)['data'].update(minPeer=0),
            'receipts': lambda t: sample(t)['data'].update(receipts=[100]*8),
            'histogram': lambda t: event(t, 'verified')['data'].update(edits={'1': 479}),
            'clock': lambda t: sample(t).update(mono=1),
            'kill': lambda t: event(t, 'killed')['data'].update(status=0),
            'digest': lambda t: event(t, 'saved')['data'].update(checks={}),
            'early spare': lambda t: next(r for r in t['standby'] if r['event'] == 'resume')
                                     .update(utc=STEADY, mono=STEADY),
            'tail': lambda t: t['standby'].__setitem__(
                slice(1+t['standby'].index(next(r for r in t['standby'] if r['event'] == 'received')), -1),
                packed('restore', FINISH-50000, 5, 210000)),
            'lost client': lambda t: event(t, 'interactive')['data']['names'].pop(),
        }
        for case, change in cases.items():
            with self.subTest(case):
                data = traces()
                change(data)
                with self.assertRaises(ValueError):
                    verify(data, *ARGS)
