"""Plain listing of part of a chip image.

    python3 dis.py <image> <start> <end>        addresses in hex, as the CPU sees them

A 32K image is the top half of memory (8000h up). A 64K image is listed at its own addresses.
The listing is linear: started in the middle of an instruction or in a table, it prints rubbish
until it falls back into step, so start at a known entry point."""
import sys
import hc11

def load(path):
    d = open(path, 'rb').read()
    m = bytearray(0x10000)
    if len(d) == 0x10000: m[:] = d
    else: m[0x10000 - len(d):] = d
    return m

def listing(m, a, b):
    out = []; pc = a
    while pc < b:
        r = hc11.dis1(m, pc)
        if not r:
            out.append('%04X  db %02X' % (pc, m[pc])); pc += 1; continue
        n, mn, mode, opd, ex = r
        bs = ' '.join('%02X' % m[pc + i] for i in range(n))
        if mode == 'rel': s = '%04X' % opd
        elif mode == 'imm': s = '#%X' % opd
        elif mode in ('dir', 'ext'): s = '%04X' % opd
        elif mode == 'ind': s = '%X,%s' % (opd, ex if isinstance(ex, str) else 'X')
        else: s = '' if opd is None else str(opd)
        if ex is not None and mode != 'ind': s += ' ' + str(ex)
        out.append('%04X  %-12s %-6s %s' % (pc, bs, mn, s)); pc += n
    return '\n'.join(out)

if __name__ == '__main__':
    if len(sys.argv) != 4: sys.exit(__doc__)
    print(listing(load(sys.argv[1]), int(sys.argv[2], 16), int(sys.argv[3], 16)))
