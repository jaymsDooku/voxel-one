import unittest

from run import numeric
from verify import verify, VERSION, NS


class EvidenceTest(unittest.TestCase):
    def setUp(self):
        self.events = [('ready', dict(players=256, version=VERSION[256], hz=20, seed=42,
                                      joinNs=[NS]*256, idleCheckpointNs=1, cpus=4))]
        histogram = dict(n=5120, p50=80, p95=100, p99=150, max=160)
        for i in range(-12, 15):
            self.events.append(('sample', dict(
                second=i, wallNs=1000*NS, cpuNs=500*NS, received=5120, flushed=12000,
                dispatch=histogram.copy(), render=histogram.copy(), age=histogram.copy(),
                windows=[[50*NS, NS, 3*NS]+[0]*10 for _ in range(20)],
                updates=[19]*256, receipts=[min(11, i+1)]*8,
                ackNs=[100*NS]*8 if 0 <= i < 11 else [], storageNs=NS if i == 7 else 0)))
        self.events += [('verified', dict(players=256, edits={'120':88}, checkpointNs=1)),
                        ('profile', {'owner.site':1}), ('stopped', dict(sessions=0))]

    def test_ties_and_negative_evidence(self):
        self.assertEqual(verify(self.events, 256, 20)['status'], 'within')
        self.events[15][1]['cpuNs'] = 3000*NS
        self.events[15][1]['windows'][0][2] = 40*NS
        result = verify(self.events, 256, 20)
        self.assertEqual(result['first'], '2')
        self.assertEqual(result['breaches']['2'], ['processCpu', 'ownerBusy'])

    def test_missing_or_reordered_data(self):
        for bad in [self.events[:-1], self.events[:20]+self.events[21:],
                    self.events[:18]+self.events[17:18]+self.events[19:]]:
            with self.assertRaises(ValueError):
                verify(bad, 256, 20)
        with self.assertRaises(ValueError):
            verify(self.events, 512, 20)
        self.events[-2][1].clear()
        with self.assertRaises(ValueError):
            verify(self.events, 256, 20)

    def test_activity_requires_every_peer(self):
        for _, row in self.events[13:28]:
            row['updates'][17] = 0
        with self.assertRaises(ValueError):
            verify(self.events, 256, 20)

    def test_partial_underdelivery(self):
        for _, row in self.events[13:16]:
            row['updates'][12] = 0
        self.events[15][1]['received'] = 140
        result = verify(self.events, 256, 20)
        self.assertEqual(result['breaches']['2'], ['silentNeighbor', 'moveDelivery'])

    def test_no_missed_receipts(self):
        self.events[14][1]['ackNs'].pop()
        with self.assertRaises(ValueError):
            verify(self.events, 256, 20)

    def test_numeric_payload(self):
        self.assertFalse(numeric({'log':['unsafe']}))
        self.assertFalse(numeric({'number':float('nan')}))
