# Daughter box PCB, rev A

KiCad 9 project for the box: one 50 x 110 mm two-layer board that slides into the
card slots of a Hammond 1455C1202 aluminium case (120 x 54 x 23 mm, plastic end panels).

**Not built or tested.** The breadboard comes first; this board waits until the
breadboard has talked to the bike.

![top](fab/render-top.png)

## Files

| File | What it is |
|---|---|
| `box.kicad_pro`, `box.kicad_sch`, `box.kicad_pcb` | Open these in KiCad 9 |
| `box.kicad_sym`, `sym-lib-table` | Project symbols (line driver, breakouts, wire pads) |
| `box.kicad_dru` | One extra rule: a single thermal spoke is enough |
| `fab/16M-box-A-gerbers.zip` | Gerbers and drill files |
| `fab/16M-box-A-schematic.pdf` | Schematic |
| `bom.csv` | Parts for this board |
| `design.py` | Every part and net, in one place. Edit this, not the KiCad files |
| `symbols.py`, `make_sch.py`, `make_pcb.py`, `route.py`, `make_bom.py` | Rebuild everything from `design.py` |

Rebuild, in order:

```
python3 symbols.py
python3 make_sch.py
python3 make_pcb.py
python3 route.py /path/to/freerouting-1.9.0.jar
python3 make_bom.py
```

`route.py` needs Java and `xvfb-run` (Freerouting 1.9 wants a display even in CLI mode).
A few runs are hand-laid in `route.py` before the autorouter runs, because Freerouting
kept leaving them unrouted. Ground is not autorouted: it is the two pours plus stitching vias.

DRC: no errors, no unconnected items. The warnings are silkscreen overlaps (cosmetic, the
fab clips silk off pads) and two footprints changed from the library on purpose: the
module's ground-pad vias are opened from 0.2 to 0.3 mm (OSH Park drills nothing under
0.254 mm), and C1's upright-can outline moved off the silkscreen because C1 lies flat.

## Ordering

OSH Park, 2 layer: 110 x 50 mm is 8.53 sq in, so **$42.63 for three boards**, shipping included.
OSH Park takes `box.kicad_pcb` as it is; the Gerber zip is there for anyone else.

JLCPCB with assembly of the surface-mount parts (module, both L9637Ds, the 0805/1206 parts):
upload `fab/16M-box-A-gerbers.zip`, turn on PCB Assembly (top side), then give it
`fab/jlc-bom.csv` and `fab/jlc-cpl.csv`. Everything through-hole is left for hand soldering.
Check the rotation preview before paying: KiCad and JLC sometimes disagree on a part's zero angle.
`make_jlc.py` regenerates both files.

## How this differs from the breadboard

- **Regulator is a TSR 1-2433 (3.3 V)**, not the 2450. The bare module runs on 3.3 V and nothing on the board needs 5 V.
- **Bare ESP32-WROOM-32E module** soldered to the board, not a dev board. It has no USB, so:
  - J5 is the programming header: GND, TXD0, RXD0, EN, IO0, 3V3. Use a **3.3 V** USB-serial adapter (adapter TX to RXD0, RX to TXD0).
  - To flash: hold BOOT (SW2), tap RESET (SW1), let go of BOOT, then upload. After the first flash, updates go over wifi.
  - EN and IO0 have 10k pull-ups and EN has a 1 uF delay cap, which the dev board used to supply.
- **L9637Ds solder straight to the board** (SOIC-8). No adapter boards.
- **ADS1115 and MAX3232 are the same breakouts**, soldered down on 1x10 header pins, components facing the middle of the board. Nothing sits under them.
- **C1 is 220 uF 35 V in an 8 mm can, laid flat** over the "C1 body" outline for height. `+` marks pad 1.
- R2 and the module support parts are 0805/1206 SMD. Everything else is through-hole.
- MAX3232 T2IN is tied to ground instead of floating.

## Breakout pin order: check before soldering

The footprints follow:

- **ADS1115**, Adafruit 1085 order: VDD, GND, SCL, SDA, ADDR, ALRT, A0, A1, A2, A3. ADDR is grounded on the board (address 48h). Most clones match, but not all. Compare yours with the silkscreen on the breakout.
- **MAX3232**, SparkFun BOB-11189: T1OUT, T2OUT, R1IN, R2IN, VCC, GND, T1IN, T2IN, R1OUT, R2OUT.

If a clone's order differs, the board is wrong for it. Don't bodge it with crossed wires on 12 V hardware.

## In the case

- The antenna end (silkscreen "antenna end", no copper) goes at one **plastic** end panel. Aluminium blocks wifi and Bluetooth everywhere else.
- Wires leave through the other end panel, through a grommet or cable gland.
- The case's slots grip the long edges, so there's no copper within 2.5 mm of them.
- **Height has not been checked against the case.** The tallest parts are the TSR 1 (about 10 mm) and the two breakouts on their headers. Check the slot height in Hammond's drawing before ordering.
- SW2 is also the wifi button the firmware uses (short press toggles wifi, 5 s hold resets). Once the case is shut, wire a panel-mount momentary switch from J5 pin 5 (IO0) to pin 1 (GND) and put it in an end panel.
- To see D3, bend its legs so it points out of the antenna-end panel and drill a 3 mm hole there.
