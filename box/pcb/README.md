# Daughter box PCB, rev B

KiCad 9 project for the box: one 50 x 110 mm two-layer board that slides into the card
slots of a Hammond 1455C1202 aluminium case (120 x 54 x 23 mm, plastic end panels).
Rev B is drawn to be **assembled complete by JLCPCB**: every part on it comes from
their library, and every wire lands on a screw terminal.

**Ordered 2026-12-14, not yet received.** 5 boards, 2 of them assembled, $176 shipped with duty
prepaid. Not built or tested until they arrive. Rev A (breakout boards on headers, solder pads for
the wires, meant for hand assembly) is in git history at commit `616f3d3`.

![top](fab/render-top.png)

## Wires

Six 2-way screw terminals along the wire end, 3.5 mm pitch, 16 to 24 AWG.
Top to bottom, as printed beside them:

| Terminal | Upper | Lower |
|---|---|---|
| J3 | wideband 1 return | wideband 1 signal |
| J9 | wideband 2 return | wideband 2 signal |
| J2 | ground | **L** (plug pin 1, blue) |
| J8 | ground | **K** (plug pin 3, white) |
| J4 | ground | AiM RS-232 |
| J1 | ground | **+12 V** switched, fused at the tap |

The bike plug's pin 2 (white/red tracer) goes to J2's ground. J8's ground is a spare.

J6, the 4-pin header by the RESET button, is for the outside of the case once it's shut:
pin 1 to a panel button (the BOOT/wifi button, other side to pin 2), pin 3 to a panel
LED's anode (cathode to pin 4). The LED already has its 1 k resistor on the board.

## On the bench

- **JP3 and JP4** are bridged solder jumpers between each line driver (with its pull-up)
  and the terminal. Cut JP3 with a knife to take the K driver off the bike, JP4 for L.
  A blob of solder puts it back.
- **JP1 and JP2** are open. Bridge one when a wideband controller has no separate signal
  return, so its return input is grounded.
- **Test pads:** TP1 K, TP2 L, TP3 TX, TP4 RX, TP5 3.3 V, TP6 12 V, TP7 ground.
- **J5** is the programming header: GND, TXD0, RXD0, EN, IO0, 3V3. JLC can't load
  firmware, so the first flash is yours: a **3.3 V** USB-serial adapter (its TX to RXD0,
  RX to TXD0, grounds together, and its 3.3 V to 3V3 only if nothing else powers the
  board). Hold BOOT, tap RESET, let go of BOOT, upload. Later updates go over the
  box's own wifi, see [../README.md](../README.md#updating-the-firmware).

## Ordering from JLCPCB

1. Upload `fab/16M-box-B-gerbers.zip`. Leave the board options at their defaults.
2. Turn on PCB Assembly: **Standard**, **top side**.
3. Upload `fab/jlc-bom.csv` and `fab/jlc-cpl.csv`.
4. Check the placement preview. KiCad and JLC disagree on some parts' zero angle;
   `make_jlc.py` already turns the module and the SOIC and VSSOP chips. Check these:
   - ESP32 module: antenna over the bare strip at the "antenna end".
   - U1, U3, U4, U5: JLC's pin 1 dot on the corner with the small triangle on the board.
   - D1, D2 (diodes): the band at the end marked on the board.
   - C1: the + side on the "+" mark.
   - Screw terminals: wire entry facing the board's end, not inward.

   Rotate anything that's wrong in 90 degree steps, and record the angle in `ROT_FIX`
   in `make_jlc.py` for next time.

Through-hole parts (terminals, headers, the regulator) are assembled too, which JLC
charges extra for.

What the first order taught:

- **JLC's stock is not LCSC's.** The first SMCJ24A (C19077604) showed plenty at LCSC and none
  at JLC; it was swapped for C10771 in the parts dialog, and `design.py` now names that one. Any
  unidirectional SMCJ24A in SMC does.
- **The preview is where angles get fixed.** The desktop app (JLCONE) shows the placement but has
  no way to rotate a part, so the fix has to go into `jlc-cpl.csv` and be uploaded again. The
  angles now in `make_jlc.py` were checked in that preview: module, SOIC and VSSOP chips, pin
  headers. The diode bands could not be made out at preview size.
- **Choose Review Before Payment.** The review came back in about ten minutes; the placement view
  is under the order's Product Details, Part Placement tab.
- **Customs.** Duty and a disbursement fee are collected at checkout, about $41 on this order, so
  nothing is due on delivery.

## Parts

`bom.csv` lists every part with its LCSC number. The chips:

| Part | LCSC | Notes |
|---|---|---|
| ESP32-WROOM-32E-N4 | C701341 | |
| L9637D (x2) | C153038 | K and L line drivers |
| ADS1115IDGSR | C37593 | address 48h, ADDR grounded |
| MAX3232ESE+T | C15846 | AiM RS-232, first driver only |
| K7803-1000R3 | C5369647 | 6 to 36 V in, 3.3 V 1 A out, LM78xx/TSR 1 pinout |
| SMCJ24A | C10771 | 1.5 kW surge suppressor on the 12 V input |
| SS34 | C8678 | reverse polarity |

Stock was checked on 2026-12-14. If JLC shows something short, it offers substitutes
on the parts page.

## Changes from rev A

- ADS1115 and MAX3232 chips on the board instead of breakouts, with the I2C pull-ups
  and charge-pump capacitors the breakouts used to carry.
- Everything surface mount except the regulator, terminals and the two pin headers.
- K7803-1000R3 in place of the Traco TSR 1-2433 (same pinout, in JLC's library).
- Screw terminals instead of solder pads. Panel button and LED header.
- K and L each reach the bike through a solder jumper, and the pull-up sits on the
  driver side, so cutting the jumper takes both off the line.
- Test pads on the signals worth probing.

## Checks

ERC clean. DRC: no errors, no unconnected items. The warnings are silkscreen overlaps
(the fab clips silk off pads) and the module footprint's ground vias opened from 0.2 to
0.3 mm. The terminal blocks' library courtyard is wider than the real 7.0 mm body;
`box.kicad_dru` lets them sit side by side at 7.1 mm.

**Height:** the tallest parts are C1 (10.5 mm), the regulator (10.2 mm) and the terminals. The
case is now planned as a printed one sized to the board, see
[../docs/enclosure.md](../docs/enclosure.md).

## Files

| File | What it is |
|---|---|
| `box.kicad_pro`, `box.kicad_sch`, `box.kicad_pcb` | Open these in KiCad 9 |
| `box.kicad_sym`, `sym-lib-table` | Project symbols (line driver, headers) |
| `box.kicad_dru` | Extra design rules |
| `fab/` | Gerbers, JLC BOM and CPL, schematic PDF, renders |
| `bom.csv` | Parts list with LCSC numbers |
| `design.py` | Every part, net and LCSC number, in one place. Edit this, not the KiCad files |
| `symbols.py`, `make_sch.py`, `make_pcb.py`, `route.py`, `make_bom.py`, `make_jlc.py` | Rebuild everything from `design.py` |

Rebuild, in order:

```
python3 symbols.py
python3 make_sch.py
python3 make_pcb.py
python3 route.py /path/to/freerouting-1.9.0.jar
python3 make_bom.py
python3 make_jlc.py
```

`route.py` needs Java and `xvfb-run` (Freerouting 1.9 wants a display even in CLI mode).
A few runs are hand-laid in `route.py` before the autorouter starts, because Freerouting
kept leaving them unrouted: the module's 3.3 V, the ADC's ground and 3.3 V, and the 12 V
feeds.
