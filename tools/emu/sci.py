"""The ECU with its serial port, running in real time (one step taken as a microsecond).

On top of ecu.Running: the 68HC11's SCI (BAUD, SCCR2, SCSR, SCDR) with transmit and receive taking
the time a byte takes at the baud rate in force, its interrupt, and the periodic interrupt
delivered by time. A tester on the other end of the line sends bytes at its own baud rate; a byte
sent at a rate the ECU is not using arrives as a framing error and a wrong value. The engine is
turned by writing its speed straight into RAM once a revolution, as ecu.turn does.

line_echo: whether the ECU's receiver also hears what its transmitter sends (a single wire, worst
case). The tester always hears everything on the line, its own bytes included."""
import sys
import random
import emu, ecu

BAUD, SCCR2, SCSR, SCDR = 0x2B, 0x2D, 0x2E, 0x2F
TDRE, TC, RDRF, OR, FE = 0x80, 0x40, 0x20, 0x08, 0x02
TIE, TCIE, RIE, TE, RE = 0x80, 0x40, 0x20, 0x08, 0x04
E_HZ = 4_000_000
SCI_VECTOR, RTI_VECTOR = 0xFFD6, 0xFFF0
RTI_US = 4096

def rate(baud_reg):
    scp = (1, 3, 4, 13)[(baud_reg >> 4) & 3]
    return E_HZ / (16 * scp * (1 << (baud_reg & 7)))

def byte_us(bps):
    return 10 * 1e6 / bps

class SerialEcu(ecu.Running):
    def __init__(s, image, line_echo=True, seed=1):
        super().__init__(image)
        s.t = 0.0
        s.line_echo = line_echo
        s.rng = random.Random(seed)
        s.scsr = TDRE | TC
        s.rx = 0
        s.tdr = None            # byte waiting in the transmit data register
        s.shift = None          # (byte, done_at, bps) in the shifter
        s.events = []           # tester bytes on their way in: (arrives_at, byte, bps)
        s.heard = []            # everything on the line, as the tester hears it: (t, byte, bps, from_ecu)
        s.next_rti = RTI_US
        s.rpm = 0
        s.can_turn = True
        s.next_rev = 0.0
        s.scsr_read = False
        s.irq_counts = {'sci': 0, 'rti': 0}
        s.longest_masked = 0.0
        s._masked_since = None

    # ---- the SCI as the program sees it
    def r8(s, a):
        a &= 0xFFFF
        if a == SCSR:
            s.scsr_read = True
            return s.scsr
        if a == SCDR:
            if s.scsr_read:
                s.scsr &= ~(RDRF | OR | FE) & 0xFF
            return s.rx
        return super().r8(a)

    def w8(s, a, v):
        a &= 0xFFFF
        if a == SCDR:
            if s.scsr_read and s.mem[SCCR2] & TE:
                s.scsr &= ~(TDRE | TC) & 0xFF
                s.tdr = v & 0xFF
                s.load_shifter()
            s.scsr_read = False
            s.mem[SCDR] = v & 0xFF
            return
        super().w8(a, v)

    def load_shifter(s):
        if s.shift is None and s.tdr is not None:
            bps = rate(s.mem[BAUD])
            s.shift = (s.tdr, s.t + byte_us(bps), bps)
            s.tdr = None
            s.scsr |= TDRE

    # ---- the tester's side
    def send(s, b, bps, at=None):
        """Put a byte on the line from the tester, starting now (or at a given time)."""
        start = max(s.t if at is None else at, s.events[-1][0] if s.events else 0.0)
        done = start + byte_us(bps)
        s.events.append((done, b & 0xFF, bps))
        s.heard.append((done, b & 0xFF, bps, False))
        return done

    def deliver(s, b, bps):
        ecu_bps = rate(s.mem[BAUD])
        if not s.mem[SCCR2] & RE:
            return
        if abs(ecu_bps - bps) / bps > 0.03:
            b = s.rng.randrange(256); s.scsr |= FE
        if s.scsr & RDRF:
            s.scsr |= OR
        else:
            s.rx = b
        s.scsr |= RDRF

    # ---- time
    def advance(s, dt=1.0):
        s.t += dt
        if s.shift and s.t >= s.shift[1]:
            b, _, bps = s.shift
            s.heard.append((s.t, b, bps, True))
            s.shift = None
            if s.line_echo:
                s.deliver(b, bps)
            s.load_shifter()
            if s.shift is None:
                s.scsr |= TC
        while s.events and s.events[0][0] <= s.t:
            _, b, bps = s.events.pop(0)
            s.deliver(b, bps)
        if s.rpm and s.t >= s.next_rev:
            # Engine speed is put straight into RAM, at the addresses of the 916 program. Another
            # program keeps it elsewhere, so a machine that is not a 916 refuses (see machine.py).
            if not s.can_turn: raise emu.Halt('engine speed can only be faked on the 916 program')
            s.mem[ecu.TURNING[0]] |= ecu.TURNING[1]; s.mem[ecu.PICKUP_OK[0]] |= ecu.PICKUP_OK[1]
            s.w16(0xFE, max(1, min(0xFFFB, 15000000 // s.rpm)))
            s.mem[ecu.NEW_REV[0]] |= ecu.NEW_REV[1]
            s.next_rev = s.t + 60e6 / s.rpm

    def sci_pending(s):
        c = s.mem[SCCR2]
        return ((c & RIE) and (s.scsr & (RDRF | OR))) or ((c & TIE) and (s.scsr & TDRE)) or ((c & TCIE) and (s.scsr & TC))

    def enter(s, vector):
        s.push16(s.pc); s.push16(s.y); s.push16(s.x); s.push8(s.a); s.push8(s.b)
        ccr = (s.c | s.v << 1 | s.z << 2 | s.n << 3 | s.i << 4) | 0xC0
        s.push8(ccr); s.i = 1
        s.pc = s.r16(vector)

    def tick(s):
        """One step of the program, with interrupts arriving when they are due and unmasked."""
        if not s.i:
            if s._masked_since is not None:
                s.longest_masked = max(s.longest_masked, s.t - s._masked_since); s._masked_since = None
            if s.t >= s.next_rti:
                s.next_rti += RTI_US; s.irq_counts['rti'] += 1; s.enter(RTI_VECTOR)
            elif s.sci_pending():
                s.irq_counts['sci'] += 1; s.enter(SCI_VECTOR)
        elif s._masked_since is None:
            s._masked_since = s.t
        s.step()
        s.advance(1.0)

    def run_for(s, us):
        end = s.t + us
        while s.t < end:
            s.tick()

    def run_until(s, cond, limit_us):
        end = s.t + limit_us
        while s.t < end:
            s.tick()
            if cond(): return True
        return False

    def boot_serial(s):
        s.boot()                  # to the top of the main loop, interrupts still masked by the reset code
        s.next_rti = s.t + RTI_US
        return s

    def from_ecu(s, since=0.0):
        return [(t, b, bps) for t, b, bps, ecu_sent in s.heard if ecu_sent and t > since]

# ---- a tester that does what the app does
INIT_BPS = 1200 * 1.0016      # 34h: 1201.9 baud
DIAG_BPS = rate(0x23)          # 7812.5

def handshake(e, limit_us=3_000_000):
    """Wait for the ECU's six key bytes at 1200 baud, send 0F AA CC with the gaps it wants, and wait
    for it to switch to 7812.5 baud. Returns the key bytes."""
    ok = e.run_until(lambda: len(e.from_ecu()) >= 6, limit_us)
    assert ok, 'no key bytes from the ECU: %s' % e.from_ecu()
    key = [b for _, b, _ in e.from_ecu()][:6]
    for b in (0x0F, 0xAA, 0xCC):
        e.run_for(108_000)
        e.send(b, rate(0x34))
    ok = e.run_until(lambda: e.mem[BAUD] == 0x23, 1_000_000)
    assert ok, 'ECU did not switch to the diagnostic speed (BAUD=%02X)' % e.mem[BAUD]
    e.run_for(20_000)
    return key

def request(e, code, limit_us=60_000, bps=DIAG_BPS):
    """One request, as the app sends it; the reply byte, or None if the ECU stays silent."""
    since = e.t + 0.5
    e.send(code, bps)
    ok = e.run_until(lambda: any(t > since for t, _, _ in e.from_ecu(since)), limit_us)
    if not ok: return None
    got = [(t, b) for t, b, _ in e.from_ecu(since)]
    return got[0][1], got[0][0] - since
