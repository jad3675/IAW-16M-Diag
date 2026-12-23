"""An ECU built from whatever chip image it is given.

Three kinds of image have been run:

  1.6M, Ducati     32K, or 64K with the program in the top half. Reset at 8000h.
  1.6M, MV Agusta  64K with the program in the top half, the same shape. What sits below 8000h in
                   those files is never touched by the program.
  1.5M             64K with the program from 4000h and a boot block at FA00h.

RAM, the registers and the EEPROM are in the same places on all of them, so one machine serves:
the differences are where the chip sits in memory and where the main loop starts. The top of the
main loop is not looked up in a table: it is found by running the program and watching for the
jump that keeps coming back.

Engine speed can only be faked on the 916 program, whose RAM addresses are known (ecu.py); the
others run with the engine stopped, which is all the diagnostic line needs."""
import collections
import emu, ecu, sci

KINDS = {'1.6M': 'IAW 1.6M (program in the top 32K)', '1.5M': 'IAW 1.5M (program from 4000h)'}

def kind_of(image):
    if len(image) not in (0x8000, 0x10000):
        raise ValueError('a chip image is 32K or 64K, not %d bytes' % len(image))
    reset = image[-2] << 8 | image[-1]
    if len(image) == 0x10000 and reset >= 0xF000 and any(b != 0xFF for b in image[0x4000:0x5000]):
        return '1.5M'
    return '1.6M'

class Machine(sci.SerialEcu):
    def __init__(s, image, line_echo=False, loop_top=None, **kw):
        s.kind = kind_of(image)
        super().__init__(image[-0x8000:], line_echo=line_echo, **kw)
        if s.kind == '1.5M':
            s.mem[0x4000:] = image[0x4000:]
            s.rom_lo = 0x4000
            for a in range(0x0000, 0x0E00): s.mem[a] = 0
        s.image = bytes(image)
        s.stray = collections.Counter()        # writes to addresses nothing is known to live at
        s.loop_top = loop_top or find_loop_top(image)
        # The 916 program's loop is entered at 885Fh and jumps back to 885Ch; either marks it, and
        # 885Fh is where the patch tests have always started it.
        s.can_turn = s.kind == '1.6M' and s.loop_top in (ecu.LOOP_TOP - 3, ecu.LOOP_TOP)
        if s.can_turn: s.loop_top = ecu.LOOP_TOP

    def w8(s, a, v):
        a &= 0xFFFF
        if s.kind == '1.5M' and 0x1000 <= a < 0x4000:
            s.stray[a] += 1; return             # 103D is the INIT register, written at reset
        super().w8(a, v)

    def boot(s):
        """Runs the reset code to the top of the main loop."""
        s.pc = s.r16(0xFFFE); s.sp = 0x3FF
        passes = 0
        for _ in range(2_000_000):
            if s.pc == s.loop_top:
                passes += 1
                # The 1.6M arrives once, interrupts still masked, and that is the place to start.
                # The 1.5M passes through on its way into the boot block and back, so wait until
                # it arrives with interrupts on.
                if s.kind == '1.6M' or not s.i or passes > 2: break
            s.step()
        else:
            raise emu.Halt('never reached the main loop, pc %04X' % s.pc)
        s.rti = s.r16(0xFFF0)
        return s

_found = {}

def find_loop_top(image, steps=1_200_000):
    """The address the main loop jumps back to: the commonest backward jmp once the program is running."""
    key = hash(bytes(image))
    if key in _found: return _found[key]
    class Probe(Machine):
        def __init__(s, image): Machine.__init__(s, image, loop_top=-1)
    e = Probe(image); e.pc = e.r16(0xFFFE); e.sp = 0x3FF
    back = collections.Counter()
    for i in range(steps):
        pc = e.pc
        if e.mem[pc] == 0x7E:
            to = e.mem[pc + 1] << 8 | e.mem[pc + 2]
            if to < pc: back[to] += 1
        e.step()
        # the loop waits on work the periodic interrupt does, so it has to keep arriving
        if i % ecu.TICK_STEPS == 0 and i > 60_000 and not e.i:
            e.interrupt(e.r16(0xFFF0))
    if not back: raise emu.Halt('no main loop found: the program never jumped back')
    _found[key] = back.most_common(1)[0][0]
    return _found[key]

def load(path, **kw):
    return Machine(open(path, 'rb').read(), **kw)
