"""Check the published protocol guide against its Java source."""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]
SITE = ROOT / 'website/dist'


class NetworkingSiteTest(unittest.TestCase):
    def test_navigation_and_build(self):
        for directory in (SITE, SITE / 'client'):
            for page in ('index', 'docs', 'progress'):
                html = (directory / (page + '.html')).read_text()
                self.assertIn('href="networking.html"', html.split('</header>')[0])
        for suffix in ('html', 'css', 'js'):
            name = 'networking.' + suffix
            self.assertEqual((SITE / name).read_bytes(), (SITE / 'client' / name).read_bytes())

    def test_wire_tags(self):
        protocol = (ROOT / 'voxel-core/src/main/java/dev/jayms/net/Protocol.java').read_text()
        guide = (SITE / 'networking.js').read_text()
        tags = re.findall(r"\['([A-Z_]+)','(?:Both|To client|To server)'", guide)
        self.assertEqual(len(set(tags)), 22)
        for number, tag in enumerate(tags, 1):
            self.assertRegex(protocol, rf'\b{tag}\s*=\s*{number}\b')


if __name__ == '__main__':
    unittest.main()
