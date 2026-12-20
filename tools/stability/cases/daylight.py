"""Daylight edges must agree across islands without hiding local changes to sky light."""

CLIENTS = 2
SITES = (8, 1032)


def _pair(s, label, west, east):
    checks = []
    for x, (normal, inverted) in zip(SITES, (west, east)):
        for offset, power in ((0, normal), (2, inverted)):
            checks.append(f'if block {x + offset} 70 24 daylight_detector[power={power}]')
    s.observe(label, s.test(' '.join(checks)), True)


def run(s):
    for name, x in zip(s.names, SITES):
        s.move(name, x, z=24, y=-63)
        s.force(x - 18, 6, x + 20, 42)
        s.fill('stone', x, 69, 24, x + 2, 69, 26)
        s.move(name, x, z=26, y=70)
    if s.profile != 'vanilla':
        s.until(lambda: len({handle for name, (handle, _) in s.clocks().items() if name in s.names}) == 2,
                'the detector sites must have separate owners')

    s.cmd('tick freeze')
    try:
        # Installation inside an existing epoch is not itself a daylight edge.
        s.step(20 - s.ticks() % 20 + 5)
        for x in SITES:
            s.cmd(f'setblock {x} 70 24 daylight_detector')
            s.cmd(f'setblock {x+2} 70 24 daylight_detector[inverted=true]')
        s.step(14)
        _pair(s, 'before-first-edge', (0, 0), (0, 0))
        s.step()
        _pair(s, 'noon', (15, 0), (15, 0))

        # No calendar progression. An opaque roof affects only the western detectors.
        s.fill('stone', -10, 73, 6, 28, 73, 42)
        s.cmd('setblock 8 71 24 torch')
        s.check(s.test('if block 8 71 24 torch'), 'torch was not supported')
        s.step(19)
        _pair(s, 'roof-before-edge', (15, 0), (15, 0))
        s.step()
        _pair(s, 'roof-and-torch', (0, 15), (15, 0))
        s.cmd('time set 18000')
        s.step(20)
        _pair(s, 'night-under-roof', (0, 15), (0, 11))
        s.cmd('time set 6000')
        s.fill('air', -10, 73, 6, 28, 73, 42)
        s.step(20)
        _pair(s, 'open-sky-with-torch', (15, 0), (15, 0))

        s.cmd('time set 18000')
        s.step(19)
        _pair(s, 'before-midnight-edge', (15, 0), (15, 0))
        s.step()
        _pair(s, 'midnight', (0, 11), (0, 11))
        s.cmd('setblock 8 71 24 air')
        s.cmd('time add 12000')
        s.step(20)
        _pair(s, 'noon-again', (15, 0), (15, 0))

        # The sensors should see the weather change even with time still frozen.
        s.cmd('weather thunder 10000')
        s.step(140)
        s.observe('storm', s.test(' '.join(
            f'unless block {x} 70 24 daylight_detector[power=15] '
            f'unless block {x+2} 70 24 daylight_detector[power=0]' for x in SITES)), True)
        s.cmd('weather clear 10000')
        s.step(140)
        _pair(s, 'cleared', (15, 0), (15, 0))

        # Player interaction refreshes immediately rather than waiting for the calendar.
        s.step(3)
        s.packet(s.names[0], 'use_on', x=8, y=70, z=24, face=1)
        s.step(2)
        s.observe('manual-inversion', s.test('if block 8 70 24 daylight_detector[inverted=true,power=0]'), True)

        # Compare the actual twilight ramp with vanilla, not a hard-coded table of day ticks.
        s.cmd('time set 11800')
        s.rule('advance_time', 'true')
        for n in range(3):
            s.step(15 if n == 0 else 80)
            power = next(i for i in range(16) if s.test(f'if block 1032 70 24 daylight_detector[power={i}]'))
            s.observe(f'sunset-{n}', power)
            s.observe(f'same-inversion-{n}', any(s.test(
                f'if block 8 70 24 daylight_detector[power={i}] if block 1034 70 24 daylight_detector[power={i}]')
                for i in range(16)), True)
    finally:
        s.cmd('tick unfreeze')
