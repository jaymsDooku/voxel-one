"""Compile each worker, with a single mandatory suite before scheduling the fleet."""
import os
from pathlib import Path
import re
import subprocess
import sys

SUITE = ('MixedReceiptTest', 'WorldDirectoryTest', 'TrialRelayTest')


def diagnostics(text):
    # Only fixed labels and numeric fields may leave the private build log.
    text = re.sub(r'\x1b\[[0-9;]*m', '', text)
    for label in ('COMPILATION ERROR', 'Could not resolve dependencies', 'Could not transfer artifact',
                  'OutOfMemoryError', 'TimeoutException', 'SocketException', 'AssertionFailedError',
                  'maven-compiler-plugin', 'maven-surefire-plugin'):
        if label in text:
            print('Maven marker', label)
    for name in SUITE:
        pattern = (r'Tests run: (\d+), Failures: (\d+), Errors: (\d+), Skipped: (\d+)'
                   r'.*? in dev\.jayms\.net\.' + name + r'\b')
        for counts in re.findall(pattern, text)[:1]:
            print(name, 'run failures errors skipped', *counts)
        lines = re.findall(name + r'\.java:(\d+)\)', text)
        if lines:
            print(name, 'source lines', *lines[:5])


def main():
    if subprocess.check_output(['git', 'rev-parse', 'HEAD'], text=True).strip() != os.environ['GITHUB_SHA']:
        raise SystemExit('Checkout revision mismatch')
    tests = {'plan': SUITE, 'worker': SUITE[:1]}[sys.argv[1]]
    log = Path(os.environ['RUNNER_TEMP'])/'build.log'
    with log.open('wb') as stream:
        result = subprocess.run(['mvn', '-B', '-ntp', '-pl', 'distribution', '-am',
                                 '-Dtest='+','.join(tests), '-Dsurefire.failIfNoSpecifiedTests=false',
                                 'test'], stdout=stream, stderr=subprocess.STDOUT)
    if result.returncode:
        diagnostics(log.read_text(errors='replace'))
        raise SystemExit(f'Maven failed with status {result.returncode}')
    for test in tests:
        if not Path(f'target/surefire-reports/TEST-dev.jayms.net.{test}.xml').is_file():
            raise SystemExit(f'Missing Surefire report for {test}')
    if subprocess.check_output(['git', 'status', '--porcelain']):
        raise SystemExit('Checkout dirty after build')


if __name__ == '__main__':
    main()
