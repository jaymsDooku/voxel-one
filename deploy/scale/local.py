"""Exercise a packed reserve locally, without creating any eligible fleet evidence."""
import tempfile
from pathlib import Path
from run import worker
from verify import world


def smoke():
    with tempfile.TemporaryDirectory(prefix='scale-') as folder:
        events = []
        readings = []

        def capture(event, **data):
            readings.append(data)

        worker(Path(folder), [40, 41], 'preflight', [0, 0, 0], capture, events.append)
        for i in range(40, 42):
            rows = [r for r in events if r['id'] == f'scale{i}' and r['event'] != 'provision']
            print(i, world(rows, i, 'preflight', 0, 0, 0)['metrics'])
        print({key: max(r[key] for r in readings) for key in ('rssKiB', 'threads', 'cpuMs')})


if __name__ == '__main__':
    smoke()
