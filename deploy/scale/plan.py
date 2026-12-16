"""UTC milliseconds. World numbers are durable across the handoff."""
import json
import sys
import time


def plan(mode, epoch):
    count, lead, seconds = {
        'pilot': (2, 420, 60),
        'step': (12, 540, 300),
        'trial': (40, 1920, 300),
    }[mode]
    roles = {'standby': [40, 41]}
    first = 0
    while first < count:
        size = 2
        roles[str(len(roles)-1)] = list(range(first, first+size))
        first += size
    steady = epoch + seconds*1000
    return roles, steady, steady+(550000 if mode == 'trial' else 310000), lead


if __name__ == '__main__':
    roles, _, _, lead = plan(sys.argv[1], 0)
    print('roles='+json.dumps([r for r in roles if r != '0' and (r != 'standby' or sys.argv[1] != 'trial')]))
    print(f'epoch={(int(time.time())+lead)*1000}')
