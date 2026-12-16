"""One hosted job. Keep the working tree, private runtime and export directories separate."""
import hashlib
import json
import os
import re
import threading
from plan import plan
from pathlib import Path
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
import zipfile


def now():
    return time.time_ns() // 10**6


def files(world):
    names = [f'world-{world}.identity']
    names += [f'world-{world}/{part}' for part in
              ('identity', 'world.dat', 'world.dat.checkpoint', 'world.dat.city')]
    names += [f'{world}p{i}.{suffix}' for i in range(250) for suffix in ('home', 'assigned')]
    return names


def digest(data):
    return hashlib.sha256(data).hexdigest()


def snapshot(root, world):
    paths = files(world)
    history = f'world-{world}/world.dat.city.history'
    if (root/history).exists():
        paths.append(history)
    manifest = {}
    for name in paths:
        file = root/name
        if file.is_symlink() or file.parent.is_symlink() or not file.is_file():
            raise ValueError('unsafe or incomplete snapshot')
        manifest[name] = digest(file.read_bytes())
    return digest(json.dumps(manifest, sort_keys=True).encode()), paths


def transfer(root, path, world, receive):
    if receive:
        with zipfile.ZipFile(path) as archive:
            names = archive.namelist()
            required = files(world)
            if sorted(names) not in (sorted(required), sorted(required+[f'world-{world}/world.dat.city.history'])):
                raise ValueError('unexpected file list')
            for name in names:
                dest = root/name
                dest.parent.mkdir(parents=True, exist_ok=True)
                with dest.open('xb') as output:
                    output.write(archive.read(name))
    checksum, paths = snapshot(root, world)
    if not receive:
        with zipfile.ZipFile(path, 'x', zipfile.ZIP_DEFLATED) as archive:
            for name in paths:
                archive.write(root/name, name)
    return checksum


def resources(child, log, stop):
    while not stop.is_set():
        try:
            fields = Path(f'/proc/{child.pid}/stat').read_text().split()
        except (FileNotFoundError, ProcessLookupError):
            break
        if fields[2] != 'Z':
            log('usage', cpuMs=sum(map(int, fields[13:15]))*1000//os.sysconf('SC_CLK_TCK'),
                threads=int(fields[19]), rssKiB=int(fields[23])*os.sysconf('SC_PAGE_SIZE')//1024)
        stop.wait(5)


def worker(folder, worlds, phase, times, log, emit):
    report = Path('target/surefire-reports/TEST-dev.jayms.net.WorldDirectoryTest.xml')
    cp = ET.parse(report).find("properties/property[@name='java.class.path']").get('value')
    folder.mkdir(exist_ok=True)
    args = ['java', '-Xmx8g', '-Xss512k', '-cp', cp, 'dev.jayms.net.ScaleTrial',
            phase, *map(str, times), *map(str, worlds)]
    error = folder/'private.log'
    with error.open('xb') as stream, subprocess.Popen(
            args, cwd=folder, stdout=subprocess.PIPE, stderr=stream, text=True) as child:
        stop = threading.Event()
        monitor = threading.Thread(target=resources, args=(child, log, stop))
        monitor.start()
        armed = set()
        try:
            for line in child.stdout:
                item = json.loads(line)
                emit(item)
                if item['event'] == 'armed' and phase == 'victim':
                    armed.add(item['id'])
                    if armed == {f'scale{i}' for i in worlds}:
                        child.kill()
                        break
            status = child.wait(timeout=15)
        finally:
            stop.set()
            monitor.join()
            if child.poll() is None:
                child.kill()
        if phase == 'victim' and len(armed) == len(worlds) and status == -9:
            log('killed', status=status)
        elif status or phase == 'victim':
            trace = error.read_text(errors='replace')
            print(re.findall(r'\b([A-Za-z.]+(?:Exception|Error)):', trace)[:5])
            print('ScaleTrial lines', re.findall(r'ScaleTrial.java:(\d+)', trace)[:10])
            # Match only the numeric fields emitted by ScaleTrial's stale-pose assertion.
            stale = re.findall(
                r'^java\.lang\.AssertionError: stale ([0-9]+) ([0-9]+) (-?[0-9]+(?:\.[0-9]+)?) ([0-9]+) ([0-9]+)$',
                trace, re.MULTILINE)
            for values in stale[:2]:
                print('Stale peer, client tick yaw relayLagNs dispatchLagNs', *values)
            raise SystemExit('Worker failed')


def main():
    role, action = sys.argv[1:]
    env = os.environ
    epoch = int(env['EPOCH_MS'])
    mode = env['MODE']
    roles, steady, finish, _ = plan(mode, epoch)
    base = Path(env['RUNNER_TEMP'])/'scale'
    runtime = base/'runtime'
    times = (epoch, steady, finish)
    trace = base/f'{role}.jsonl'
    lock = threading.Lock()
    with trace.open('x' if action == 'start' else 'a', buffering=1) as out:
        def emit(item):
            with lock:
                print(json.dumps(item), file=out)

        def log(event, **data):
            emit(dict(event=event, utc=now(), mono=time.monotonic_ns()//10**6, data=data))

        def handoff(receive):
            root = runtime/'sandbox'
            root.mkdir(parents=True, exist_ok=True)
            checks = {str(i): transfer(root, base/f'save{i}.zip', f'scale{i}', receive)
                      for i in roles['0']}
            log('received' if receive else 'saved', checks=checks)

        host = digest(Path('/proc/sys/kernel/random/boot_id').read_bytes())
        if action == 'start':
            log('source', role=role, mode=mode, epoch=epoch, run=env['GITHUB_RUN_ID'],
                attempt=env['GITHUB_RUN_ATTEMPT'], head=env['GITHUB_SHA'], host=host)
            if role == 'capacity' and mode == 'trial':
                worker(base/'preflight', roles['standby'], 'preflight', times, log, emit)
                log('complete')
                return
            if role == 'standby':
                if mode == 'trial':
                    return
                worker(base/'preflight', roles[role], 'preflight', times, log, emit)
                log('waiting')
                if now() >= epoch-5000:
                    raise SystemExit('Late standby')
                time.sleep(max(0, (steady+24000-now())/1000))
                return
            worker(runtime, roles[role], 'victim' if role == '0' else 'survivor', times, log, emit)
            if role == '0':
                handoff(False)
                return
        elif role == 'standby' and action == 'restore':
            log('resume', host=host)
            handoff(True)
            worker(runtime, roles['0'], 'restore', times, log, emit)
        else:
            raise ValueError('unexpected role')
        log('complete')


if __name__ == '__main__':
    main()
