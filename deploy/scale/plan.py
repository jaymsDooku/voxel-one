"""UTC milliseconds. World numbers are durable across the handoff."""
import json
import sys
import time


def plan(mode, epoch):
    count, lead, seconds = {
        'pilot': (2, 420, 60),
        'step': (12, 540, 300),
        'trial': (40, 1920, 300),  # Historical cold-spare traces only.
        'warm-pilot': (3, 540, 60),
        'warm': (40, 1320, 300),
    }[mode]
    packed = mode in ('warm-pilot', 'warm')
    roles = {'standby': [40, 41, 42] if packed else [40, 41]}
    first = 0
    while first < count:
        size = 3 if packed and first < 30 else 2
        roles[str(len(roles)-1)] = list(range(first, first+size))
        first += size
    steady = epoch + seconds*1000
    return roles, steady, steady+(550000 if mode == 'trial' else 310000), lead


if __name__ == '__main__':
    roles, _, _, lead = plan(sys.argv[1], 0)
    if sys.argv[1] == 'trial':
        raise SystemExit('Cold-spare mode is replay-only')
    print('roles='+json.dumps(list(roles)))
    print(f'epoch={(int(time.time())+lead)*1000}')
