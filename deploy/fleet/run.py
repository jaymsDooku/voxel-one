"""One hosted job. Keep the working tree, private runtime and export directories separate."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
import zipfile


def now():
    return time.time_ns() // 10**6


def schedule(mode, epoch):
    full = mode == 'trial'
    steady_end = epoch + (7200000 if full else 30000)
    return steady_end, steady_end + (8 if full else 1)*180000 + 10000


def files(world):
    names = [f'world-{world}.identity']
    names += [f'world-{world}/{part}' for part in
              ('identity', 'world.dat', 'world.dat.checkpoint', 'world.dat.city')]
    names += [f'{world}p{i}.{suffix}' for i in range(125) for suffix in ('home', 'assigned')]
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


def worker(folder, world, mode, end, output, latest=0):
    report = Path('target/surefire-reports/TEST-dev.jayms.net.WorldDirectoryTest.xml')
    props = ET.parse(report).find('properties')
    cp = props.find("property[@name='java.class.path']").get('value')
    folder.mkdir(exist_ok=True)
    with (folder/f'{mode}.log').open('xb') as log:
        status = subprocess.run(['java', '-Xmx5g', '-cp', cp, 'dev.jayms.net.FleetTrial',
                                 world, mode, str(end), str(latest)], cwd=folder, stdout=output, stderr=log)
    if status.returncode:
        # Emit only exception class and source line, never arbitrary runtime messages.
        import re
        text = (folder/f'{mode}.log').read_text(errors='replace')
        for kind in re.findall(r'\b([A-Za-z.]+(?:Exception|Error)):', text)[:5]:
            print(kind)
        print('FleetTrial lines', re.findall(r'FleetTrial.java:(\d+)', text)[:10])
        raise SystemExit('Worker failed')


def main():
    role, action = sys.argv[1:]
    env = os.environ
    base = Path(env['RUNNER_TEMP'])/'fleet'
    folder = base/'runtime'
    root = folder/'sandbox'
    handoff = base/'handoff.zip'
    epoch = int(env['EPOCH_MS'])
    steady, finish = schedule(env['MODE'], epoch)
    world = 'fleet'+('0' if role=='standby' else role)
    trace = base/f'{role}.jsonl'
    with trace.open('x' if action=='start' else 'a', buffering=1) as out:
        def log(event, **data):
            print(json.dumps(dict(event=event, utc=now(), data=data)), file=out)
        if action=='start':
            log('source', role=role, mode=env['MODE'], epoch=epoch, run=env['GITHUB_RUN_ID'],
                attempt=env['GITHUB_RUN_ATTEMPT'], head=env['GITHUB_SHA'],
                host=digest(Path('/proc/sys/kernel/random/boot_id').read_bytes()),
                runnerStart=int(env['RUNNER_START']))
            if role=='standby':
                worker(base/'preflight', 'fleet8', 'active', 0, out)
                if now() >= epoch-5000:
                    raise SystemExit('Standby missed readiness deadline')
                log('waiting')
                time.sleep(max(0, (steady+18000-now())/1000))
                return
            latest = epoch-(605000 if env['MODE']=='trial' else 15000)
            worker(folder, world, 'active', steady+6000+int(role)*180000, out, latest)
            checksum = transfer(root, handoff, world, False) if role=='0' else snapshot(root, world)[0]
            log('saved', checksum=checksum)
            if role=='0':
                return
            # Recreate credentials even on an in-place restart.
            (root/'accounts.db').unlink()
        checksum = transfer(root, handoff, world, True) if role=='standby' else snapshot(root, world)[0]
        log('received', checksum=checksum)
        worker(folder, world, 'restore', finish+1000, out, finish)
        log('complete')


if __name__ == '__main__':
    main()
