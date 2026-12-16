"""Exercise one synthetic shard and the exact archive boundary without fleet attribution."""
from pathlib import Path
import tempfile
from run import transfer, worker


def main():
    with tempfile.TemporaryDirectory() as directory:
        base = Path(directory)
        bundle = base/'handoff.zip'
        expected = None
        for mode in ('active', 'restore'):
            folder = base/mode
            if mode == 'restore':
                if transfer(folder/'sandbox', bundle, 'fleet0', True) != expected:
                    raise ValueError('transfer mismatch')
            trace = base/f'{mode}.jsonl'
            with trace.open('x') as out:
                worker(folder, 'fleet0', mode, 0, out)
            print(trace.read_text(), flush=True)
            if mode == 'active':
                expected = transfer(folder/'sandbox', bundle, 'fleet0', False)


if __name__ == '__main__':
    main()
