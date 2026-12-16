import copy
import unittest

from replay import ROOT, TRIAL, load, partial, verify


class FailureEvidenceTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        reports = dict(load(ROOT/'49921341306', TRIAL))
        cls.a, cls.b = (reports[f'ceiling-1-1000-20-{i}'] for i in (1, 2))

    def test_deadline_never_qualifies(self):
        for report in (self.a, self.b):
            with self.assertRaises(ValueError):
                verify(report['events'], 1000, 20, 60)
            result = partial(report)
            self.assertEqual(result['status'], 'invalid')
            self.assertEqual(result['initialWarmupSignals'], ['processCpu', 'ownerBusy', 'moveDelivery'])
        self.assertIsNone(partial(self.a)['first'])
        result = partial(self.b)
        self.assertEqual(result['first'], '0')
        self.assertEqual(result['scoredSeconds'], 8)
        self.assertEqual(result['breaches']['0'], ['processCpu', 'ownerBusy', 'renderAge',
                                                   'editP95', 'editP99', 'moveDelivery'])

    def test_reject_unrelated_failure_or_missing_observations(self):
        for change in [lambda r: r.update(reason=3), lambda r: r['resources'].update(guard=1),
                       lambda r: r.update(exit=0), lambda r: r.update(sha='other'),
                       lambda r: r['events'].pop(13), lambda r: r['events'][-1][1].clear(),
                       lambda r: r['events'][-2][1].update(players=999),
                       lambda r: r['events'][14][1].update(received=0),
                       lambda r: r['events'][14][1]['ackNs'].clear(),
                       lambda r: r['events'][14][1]['windows'].clear()]:
            report = copy.deepcopy(self.b)
            change(report)
            with self.assertRaises(ValueError):
                partial(report)
