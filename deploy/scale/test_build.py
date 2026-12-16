from contextlib import redirect_stdout
from io import StringIO
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from build import compile_tests, diagnostics

TRANSFER = """[ERROR] Failed to execute goal on project voxel-core: Could not resolve dependencies for project voxel-core
[ERROR] dependency: example:library:jar:1
[ERROR]     Could not transfer artifact example:library:jar:1 from/to central (https://private): timeout
[ERROR] -> [Help 1]
[ERROR]
[ERROR] After correcting the problems, you can resume the build with the command
[ERROR]   mvn <args> -rf :voxel-core
"""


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

    def build_attempts(self, responses, success):
        attempts = []
        capture = StringIO()

        def invoke(command, stdout, stderr):
            code, output = responses[len(attempts)]
            attempts.append(command)
            stdout.write(output.encode())
            return subprocess.CompletedProcess(command, code)

        with tempfile.TemporaryDirectory() as d, redirect_stdout(capture), \
                patch('build.subprocess.run', side_effect=invoke), patch('build.time.sleep') as sleep:
            args = (['MixedReceiptTest'], Path(d)/'log')
            if success:
                compile_tests(*args)
            else:
                with self.assertRaises(SystemExit):
                    compile_tests(*args)
        self.assertNotIn('private', capture.getvalue())
        self.assertEqual(len(attempts), len(responses))
        self.assertEqual([False]+[True]*(len(attempts)-1), ['-U' in cmd for cmd in attempts])
        self.assertEqual([5, 15][:len(attempts)-1], [c.args[0] for c in sleep.call_args_list])

    def test_transfer_retry(self):
        self.build_attempts([(0, '')], True)
        self.build_attempts([(1, TRANSFER), (0, '')], True)
        self.build_attempts([(1, TRANSFER)]*3, False)
        self.build_attempts([(1, TRANSFER), (1, '[ERROR] COMPILATION ERROR')], False)

    def test_no_other_retries(self):
        for error in ('[ERROR] COMPILATION ERROR', '[ERROR] Unexpected error',
                      '[ERROR] Could not find artifact example', 'java.lang.AssertionError',
                      '[ERROR] Tests run: 1, Failures: 0, Errors: 1'):
            with self.subTest(error=error):
                self.build_attempts([(1, error)], False)
                self.build_attempts([(1, TRANSFER+error)], False)
        self.build_attempts([(137, TRANSFER)], False)
