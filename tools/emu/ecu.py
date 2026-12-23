"""The ECU's program run whole: reset, then its main loop and periodic interrupt, with the sensors
supplied by hand. Enough of the 68HC11's peripherals is faked for the program to run its own sums.
Timing is not modelled: there is no crank signal, and engine speed is put straight into RAM."""
import emu

class Ecu(emu.CPU):
    def __init__(s, image):
        super().__init__(image)
        s.adc = [0x80] * 8          # PE0..PE7 as the converter would read them
        s.clock = 0
        s.key_on = True
        s.regw = {}
        for a in range(0x0E00, 0x1000): s.mem[a] = 0xFF        # blank EEPROM
    def r8(s, a):
        a &= 0xFFFF
        if a < 0x40:
            if a == 0x30: return 0x80 | (s.mem[0x30] & 0x3F)                 # conversion always complete
            if 0x31 <= a <= 0x34:
                ctl = s.mem[0x30]
                ch = (ctl & 0x0C) + (a - 0x31) if ctl & 0x10 else (ctl & 0x0F)   # MULT: a group of four, else one channel
                return s.adc[ch & 7]
            if a == 0x0E: return (s.clock >> 8) & 0xFF
            if a == 0x0F: return s.clock & 0xFF
            if a == 0x2E: return 0xC0                                         # serial transmitter idle
            if a == 0x08: return (s.mem[0x08] & 0xFE) | 0x01                     # serial receive line idle
            if a == 0x0A: return 0x20 if s.key_on else 0x00                   # PE5: the ignition-on input
            if a == 0x3B: return s.mem[0x3B]
        return s.mem[a]
    def r16(s, a): return (s.r8(a) << 8) | s.r8(a + 1)
    def w8(s, a, v):
        a &= 0xFFFF
        if 0x0E00 <= a < 0x1000:
            if s.mem[0x3B] & 0x02: s.mem[a] = v & 0xFF if not (s.mem[0x3B] & 0x04) else 0xFF   # EELAT: program, or erase
            return
        if a < 0x40: s.regw[a] = v & 0xFF
        if 0x0800 <= a < 0x0E00 or 0x1000 <= a < 0x8000: return                # output latches and nothing
        super().w8(a, v)
    def step(s):
        super().step(); s.clock = (s.clock + 3) & 0xFFFF

PE = dict(o2=0, battery=1, tps=2, baro=3, water=4, screw=6, air=7)
LOOP_TOP = 0x885F            # top of the main loop: the same address in the 272.01 and 061 builds of the 916 program
TICK_STEPS = 1200          # steps of main loop between periodic interrupts, roughly 4 ms' worth
NEW_REV = (0xB6, 0x08)       # the crank handler's "new engine speed measurement" flag

RETURN_TO = 0x3FF0          # where a faked interrupt returns to: an address no program lives at on either ECU

class Running(Ecu):
    """Boots the program and then steps it a frame at a time."""
    loop_top = LOOP_TOP      # an instance may carry its own: see machine.py
    def boot(s):
        s.pc = s.r16(0xFFFE); s.sp = 0x3FF
        s.run(s.pc, stop=(s.loop_top,), maxsteps=400000)
        s.rti = s.r16(0xFFF0)
        return s
    def interrupt(s, vector):
        save = (s.a, s.b, s.x, s.y, s.sp, s.pc, s.c, s.v, s.z, s.n, s.i)
        s.push16(RETURN_TO); s.push16(s.y); s.push16(s.x); s.push8(s.a); s.push8(s.b); s.push8(0xD0)
        s.pc = vector; n = 0
        while s.pc != RETURN_TO:
            s.step(); n += 1
            if n > 50000: raise emu.Halt('interrupt handler did not return, pc %04X' % s.pc)
        s.a, s.b, s.x, s.y, s.sp, s.pc, s.c, s.v, s.z, s.n, s.i = save
        return n
    def frame(s, period=None):
        """One periodic interrupt, then one pass of the main loop as if a new speed measurement had arrived."""
        s.interrupt(s.rti)
        if period is not None:
            s.w16(0xFE, period); s.mem[NEW_REV[0]] |= NEW_REV[1]
        n = 0
        s.step(); n += 1
        while s.pc != s.loop_top:
            s.step(); n += 1
            # the program sometimes waits in its main loop for the periodic interrupt to finish a job
            # (an EEPROM write, for one), so the interrupt has to keep arriving while the loop runs
            if n % TICK_STEPS == 0 and not s.i: s.interrupt(s.rti)
            if n > 600000: raise emu.Halt('main loop did not come round, pc %04X' % s.pc)
        return n

RAM = dict(revs=0xFE, base=0xD8, fuel=0xDC, hor=0xCE, ver=0xD2, hdur=0xD0, vdur=0xD4, opening=0xCC, advance=0xF8,
           alt=0xE1, air_trim=0xE0, water_trim=0xDF, o2=0xDE, start_count=0x295, start_value=0x297, state=0xF9, fgstat=0xC6,
           d_water=0x24B, d_air=0x24C, d_tps=0x23B, d_batt=0x262, d_baro=0x101, screw=0x264, screw_key_on=0x265, screw_in_use=0x29A)
TURNING = (0xB4, 0x01)       # set by the crank handler while teeth are arriving
PICKUP_OK = (0xB6, 0x10)

def start(image, adc, settle=20):
    c = Running(image); c.adc = list(adc); c.boot()
    for _ in range(settle): c.frame()
    return c

def turn(c, rpm, frames=1):
    """Run frames with the engine turning at rpm (0 = stopped)."""
    for _ in range(frames):
        if rpm > 0:
            c.mem[TURNING[0]] |= TURNING[1]; c.mem[PICKUP_OK[0]] |= PICKUP_OK[1]
            c.frame(period=max(1, min(0xFFFB, 15000000 // rpm)))
        else:
            c.frame()

def snapshot(c):
    g8 = lambda k: c.mem[RAM[k]]; g16 = lambda k: c.r16(RAM[k])
    return dict(inj_h_ms=g16('hdur') * 0.002, inj_v_ms=g16('vdur') * 0.002, advance=g8('advance') * 0.5,
                base=g16('base'), fuel=g16('fuel'), hor=g16('hor'), ver=g16('ver'), opening=g16('opening'),
                alt=g8('alt'), air_trim=g8('air_trim'), water_trim=g8('water_trim'), o2=g8('o2'),
                start_count=g16('start_count'), start_value=g8('start_value'), state=g8('state'), fgstat=g8('fgstat'),
                water=g8('d_water') - 55, air=g8('d_air') - 55, tps=g8('d_tps'), batt=g8('d_batt'), baro=g8('d_baro'))

def calibrate(image):
    """What each diagnostic value reads for every converter value, found by running the program.
    Returns {name: [256 readings]}; a reading the program replaces with a fault default is None."""
    out = {k: [None] * 256 for k in ('water', 'air', 'tps', 'battery', 'baro')}
    keys = dict(water='d_water', air='d_air', tps='d_tps', battery='d_batt', baro='d_baro')
    c = start(image, [0x80] * 8)
    for k in range(256):
        for name in out: c.adc[PE[name]] = k
        last, same = None, 0
        for i in range(400):
            c.frame()
            now = tuple(c.mem[RAM[keys[n]]] for n in out)
            same = same + 1 if now == last else 0
            if same >= 24: break                    # the battery reading is filtered and takes a while to arrive
            last = now
        for n, v in zip(out, now): out[n][k] = v
    return out

def invert(table, want):
    """The converter value whose reading is nearest to want."""
    best = min((abs(v - want), k) for k, v in enumerate(table) if v is not None)
    return best[1]
