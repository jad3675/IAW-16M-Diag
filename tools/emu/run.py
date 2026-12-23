"""Runs a chip image as an ECU and talks to it the way a tester does.

    python3 run.py <image>                    wake-up bytes, handshake, every request's reply
    python3 run.py <image> --tests 83 85      also run those actuator tests (hex) and show what moved
    python3 run.py <image> --echo             as on a single wire, where the ECU hears itself

Nothing is written anywhere, and the image is not changed."""
import sys, collections
import sci, machine

def wake_and_handshake(e, limit_us=3_000_000):
    ok = e.run_until(lambda: len(e.from_ecu()) >= 6, limit_us)
    key = [b for _, b, _ in e.from_ecu()]
    if not ok: return key, False
    for b in (0x0F, 0xAA, 0xCC):
        e.run_for(108_000); e.send(b, sci.rate(0x34))
    ok = e.run_until(lambda: e.mem[sci.BAUD] == 0x23, 1_000_000)
    e.run_for(20_000)
    return key, ok

class Watch(machine.Machine):
    """Counts which bits of the output registers change while a test runs."""
    QUIET = (sci.SCDR, 0x22, 0x23, 0x25, 0x3A)          # serial data, timer flags, the watchdog
    def __init__(s, *a, **k):
        super().__init__(*a, **k); s.moved = collections.Counter(); s.watching = False; s.last = {}
    def w8(s, a, v):
        a &= 0xFFFF
        if (a < 0x40 or 0x0800 <= a < 0x0E00) and a not in s.QUIET:
            # the output latches above 0800h are write-only, so what they hold is remembered here
            changed = (s.last.get(a, s.mem[a]) ^ v) & 0xFF; s.last[a] = v & 0xFF
            if s.watching:
                for bit in range(8):
                    if changed >> bit & 1: s.moved[(a, 1 << bit)] += 1
        super().w8(a, v)

def report(path, echo=False):
    e = machine.load(path, line_echo=echo); e.boot_serial()
    print('%s: %s, main loop at %04X' % (path, machine.KINDS[e.kind], e.loop_top))
    key, ok = wake_and_handshake(e)
    print('wake-up bytes: %s' % (' '.join('%02X' % b for b in key) or 'none'))
    print('after 0F AA CC: %s' % ('%.1f baud, diagnostic mode' % sci.rate(e.mem[sci.BAUD]) if ok else 'no switch (BAUD %02X)' % e.mem[sci.BAUD]))
    if not ok: return
    replies = {}
    for c in range(1, 0x51):
        r = sci.request(e, c)
        replies[c] = None if r is None else r[0]
    line = []
    for c, v in replies.items():
        if c > 0x30 and v is None: continue
        line.append('%02X:%s' % (c, '--' if v is None else '%02X' % v))
    print('requests (-- is silence): ' + ' '.join(line))
    text = lambda cs: ''.join(chr(replies[c]) if replies[c] is not None and 0x20 <= replies[c] < 0x7F else '.' for c in cs)
    print('17h to 21h as text: %r   22h to 2Ah: %r' % (text(range(0x17, 0x22)), text(range(0x22, 0x2B))))
    r = sci.request(e, 0x0A)
    if r: print('a reply takes %.1f ms' % (r[1] / 1000))

def run_test(path, code, echo=False):
    e = Watch(open(path, 'rb').read(), line_echo=echo); e.boot_serial()
    key, ok = wake_and_handshake(e)
    if not ok: return print('test %02X: no handshake' % code)
    r = sci.request(e, 0xAA, limit_us=600_000); entered = r and r[0]
    r = sci.request(e, code, limit_us=600_000) if entered == 0xAA else None
    ack = r and r[0]; result = None
    if ack == code:
        e.watching = True; since = e.t
        e.run_until(lambda: any(b in (0xFF, 0xEE) for _, b, _ in e.from_ecu(since)), 8_000_000)
        result = [b for _, b, _ in e.from_ecu(since)]; e.watching = False
    r = sci.request(e, 0xFF, limit_us=600_000); left = r and r[0]
    moved = ', '.join('%04X bit %02X x%d' % (a, m, n) for (a, m), n in sorted(e.moved.items()) if n >= 2)
    h = lambda v: '--' if v is None else '%02X' % v
    print('test %02X: AA->%s  %02X->%s  result %s  FF->%s | moved: %s' % (
        code, h(entered), code, h(ack), ' '.join('%02X' % b for b in result) if result else '--', h(left), moved or 'nothing'))

if __name__ == '__main__':
    args = [a for a in sys.argv[1:] if not a.startswith('--')]
    if not args: sys.exit(__doc__)
    echo = '--echo' in sys.argv
    report(args[0], echo)
    if '--tests' in sys.argv:
        print('FF is passed, EE is failed. With no coil or injector on the end of the wire, those tests fail; what matters is which output moved.')
        print('Time inside a test is not modelled, so how long one runs means nothing.')
        for c in args[1:]: run_test(args[0], int(c, 16), echo)
