"""Execute one disposable JVM. Export only numeric measurements and stack aggregates."""
import json
import math
import os
from pathlib import Path
import re
import resource
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET

from verify import verify, require

GIB = 1024**3


def preflight(n):
    require(resource.getrlimit(resource.RLIMIT_NOFILE)[0] >= 16384, 'open file limit')
    required = 4*n + 400
    limit = resource.getrlimit(resource.RLIMIT_NPROC)[0]
    require(limit == -1 or limit >= required, 'thread limit')
    for name, size in [('pids', required), ('memory', 11*GIB)]:
        path = Path('/sys/fs/cgroup') / (name+'.max')
        if path.exists() and (limit := path.read_text().strip()) != 'max':
            used = int(path.with_suffix('.current').read_text())
            require(int(limit)-used >= size, 'cgroup headroom')
    require(len(os.sched_getaffinity(0)) >= 4, 'cpu')
    require(available() >= 11*GIB, 'memory')


def available():
    return int(re.search(r'MemAvailable:\s+(\d+)', Path('/proc/meminfo').read_text())[1])*1024


def execute(work, n, hz, stats, seconds):
    report = Path('target/surefire-reports/TEST-dev.jayms.net.CeilingTest.xml')
    cp = ET.parse(report).find("properties/property[@name='java.class.path']").get('value')
    args = ['java', '-Xms1g', '-Xmx6g', '-Xss512k', '-XX:MaxDirectMemorySize=1g',
            '-cp', cp, 'dev.jayms.net.CeilingTrial', str(n), str(hz), str(seconds)]
    with (work/'trace').open('wb') as trace, (work/'log').open('wb') as log:
        with subprocess.Popen(args, cwd=work, stdout=trace, stderr=log) as process:
            deadline = time.monotonic()+420
            root = Path('/proc')/str(process.pid)
            try:
                while process.poll() is None:
                    time.sleep(.5)
                    if process.poll() is not None:
                        break
                    try:
                        for key in ['fd', 'task']:
                            stats[key] = max(stats[key], len(list((root/key).iterdir())))
                        match = re.search(r'VmRSS:\s+(\d+)', (root/'status').read_text())
                        if match:
                            stats['rss'] = max(stats['rss'], int(match[1])*1024)
                    except PermissionError:
                        process.wait(timeout=1)
                        break
                    except (FileNotFoundError, ProcessLookupError):
                        continue
                    if (stats['fd'] > 14000 or stats['task'] > 4*n+320 or stats['rss'] > 10*GIB
                            or available() < 2*GIB or time.monotonic() > deadline):
                        stats['guard'] = 1
                        process.kill()
                        break
            finally:
                if process.poll() is None:
                    process.kill()
            return process.wait()


def numeric(value):
    if isinstance(value, dict):
        return all(re.fullmatch(r'[A-Za-z0-9_.$<>]+', k) and numeric(v) for k, v in value.items())
    if isinstance(value, list):
        return all(numeric(v) for v in value)
    return type(value) in (int, float) and math.isfinite(value)


def read(work):
    events = []
    for line in (work/'trace').read_text().splitlines():
        if not line.startswith('{'):
            continue
        row = json.loads(line)
        require(row['event'] in ('ready', 'sample', 'verified', 'failure', 'profile', 'stopped')
                and numeric(row['data']), 'unsafe trace')
        events.append((row['event'], row['data']))
    return events


def main(n, hz, output, seconds):
    preflight(n)
    stats = dict(fd=0, task=0, rss=0)
    report = dict(players=n, hz=hz, seconds=seconds, sha=subprocess.check_output(['git', 'rev-parse', 'HEAD'], text=True).strip(),
                  resources=stats, status='invalid')
    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        code = execute(work, n, hz, stats, seconds)
        report['exit'] = code
        log = (work/'log').read_text(errors='replace')
        reasons = ('receipt', 'edit convergence timeout', 'missing neighbor', 'missing playback',
                   'offer', 'disconnect [0-9]+', 'sessions', 'network', 'unfinished', 'storage failure')
        report['reason'] = next((i for i, r in enumerate(reasons, 1) if re.search(
            r'java\.lang\.AssertionError: '+r+r'$', log, re.M)), 0)
        if stats.get('guard'):
            report['status'] = 'guard'
        report['sourceLines'] = [int(x) for x in re.findall(r'CeilingTrial.java:(\d+)', log)[:6]]
        try:
            report['events'] = events = read(work)
            require(code == 0, 'JVM failed')
            report.update(verify(events, n, hz, seconds))
        finally:
            output.write_text(json.dumps(report))
            print(json.dumps({k:v for k,v in report.items() if k != 'events'}))


if __name__ == '__main__':
    main(int(sys.argv[1]), int(sys.argv[2]), Path(sys.argv[3]), int(sys.argv[4]))
