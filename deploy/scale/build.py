"""Compile each worker, with a single mandatory suite before scheduling the fleet."""
import os
from pathlib import Path
import re
import subprocess
import sys
import time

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


def transfer_only(text):
    """Fail closed on mixed errors, unknown Maven output or test failures."""
    text = re.sub(r'\x1b\[[0-9;]*m', '', text)
    if re.search(r'COMPILATION ERROR|Assertion(?:Failed)?Error|OutOfMemoryError|'
                 r'(?:Failures|Errors): [1-9]|<<< (?:FAILURE|ERROR)', text):
        return False
    transfer = False
    for line in text.splitlines():
        if not line.startswith('[ERROR]'):
            continue
        error = line[7:].strip()
        if not error:
            continue
        if re.match(r'(?:(?:Failed to execute goal |Plugin |Non-resolvable |'
                    r'Failed to read artifact descriptor for ).*?: )?Could not transfer artifact ', error):
            transfer = True
        elif not re.match(
                r'Failed to execute goal .*?(?:Could not resolve dependencies|'
                r'could not be resolved|unable to resolve)|'
                r'(?:Plugin |Non-resolvable ).*?(?:could not be resolved|Could not resolve)|'
                r'dependency: |Failed to read artifact descriptor for |'
                r'-> \[Help |\[Help \d+\] |To see the full stack trace|'
                r'Re-run Maven using|For more information about the errors|'
                r'After correcting the problems|mvn .* -rf ', error):
            return False
    return transfer


def compile_tests(tests, log):
    command = ['mvn', '-B', '-ntp', '-pl', 'distribution', '-am',
               '-Dtest='+','.join(tests), '-Dsurefire.failIfNoSpecifiedTests=false', 'test']
    for attempt, delay in enumerate((0, 5, 15)):
        if delay:
            print(f'Maven transfer failed, retrying in {delay}s', flush=True)
            time.sleep(delay)
        with log.open('wb') as stream:
            result = subprocess.run(command + (['-U'] if attempt else []),
                                    stdout=stream, stderr=subprocess.STDOUT)
        if result.returncode == 0:
            return
        text = log.read_text(errors='replace')
        diagnostics(text)
        if result.returncode != 1 or attempt == 2 or not transfer_only(text):
            raise SystemExit(f'Maven failed with status {result.returncode}')


def main():
    if subprocess.check_output(['git', 'rev-parse', 'HEAD'], text=True).strip() != os.environ['GITHUB_SHA']:
        raise SystemExit('Checkout revision mismatch')
    tests = {'plan': SUITE, 'worker': SUITE[:1]}[sys.argv[1]]
    log = Path(os.environ['RUNNER_TEMP'])/'build.log'
    compile_tests(tests, log)
    for test in tests:
        if not Path(f'target/surefire-reports/TEST-dev.jayms.net.{test}.xml').is_file():
            raise SystemExit(f'Missing Surefire report for {test}')
    if subprocess.check_output(['git', 'status', '--porcelain']):
        raise SystemExit('Checkout dirty after build')


if __name__ == '__main__':
    main()
