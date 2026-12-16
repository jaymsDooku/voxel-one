from contextlib import redirect_stdout
from io import StringIO
import unittest

from build import diagnostics


class Build(unittest.TestCase):
    def test_private_messages_are_not_printed(self):
        capture = StringIO()
        with redirect_stdout(capture):
            diagnostics("""[ERROR] Tests run: 7, Failures: 0, Errors: 1, Skipped: 0, Time elapsed: 25 s <<< FAILURE! -- in dev.jayms.net.WorldDirectoryTest
java.util.concurrent.TimeoutException: private details
 at dev.jayms.net.WorldDirectoryTest.test(WorldDirectoryTest.java:89)
[ERROR] Could not transfer artifact https://private
[ERROR] password=private""")
        self.assertEqual(capture.getvalue().splitlines(), [
            'Maven marker Could not transfer artifact',
            'Maven marker TimeoutException',
            'WorldDirectoryTest run failures errors skipped 7 0 1 0',
            'WorldDirectoryTest source lines 89',
        ])
