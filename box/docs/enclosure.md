# Daughter box: enclosure

**Planned, not drawn.** To be modelled once the rev B boards arrive and the real heights and
terminal positions can be measured. Nothing here has been printed.

## Printed, not the Hammond tube

The board was drawn for a Hammond 1455C1202 aluminium extrusion (120 x 54 x 23 mm, plastic end
panels): 50 mm wide, card-slot edges kept clear of copper, the module's antenna at one end so it
sits behind a plastic panel. A fully printed case is now the plan instead:

- Plastic all round, so the antenna no longer depends on which end faces where.
- Sized to the board and its terminals, not to a stock extrusion.
- Printed at home, so fit and holes can be tried as often as needed.

The Hammond remains a fallback: buy the tube and print only the two end panels.

## Material

- **ASA or ABS.** Both stay solid to about 95 to 100 °C. PETG softens around 75 to 80 °C, and PLA
  far lower; neither belongs on a 916, whose exhausts run up under the tail.
- ASA prints like ABS and stands up to sunlight better.
- Both want an enclosed printer, or they warp and split between layers.
- Keep the box away from the exhausts and the rear header whatever it is printed in.

## Holding the board

Rev B has **no mounting holes**. It was drawn to slide into the extrusion's slots, which is why its
long edges have 2.5 mm with no copper. So the case gets **two rails** along the inside walls, a
slot about 1.7 mm wide gripping those edges. The board slides in, and sits clear of the floor with
no standoffs.

## Shape

- **Base and lid**, split horizontally. The terminal screws face up and need a screwdriver from
  above, so the lid has to come off.
- **Brass heat-set inserts** in the base for the lid screws.
- **A gasket groove** round the joint, with a printed TPU gasket or O-ring cord.
- **Inside height** about 16 to 18 mm: the tallest parts are C1 (10.5 mm) and the regulator
  (10.2 mm), plus the board.
- **A 3 mm hole or light pipe** over D3, and a hole for a panel button wired to J6 (pins 1 and 2),
  since BOOT is the wifi button and is shut inside. J6 pins 3 and 4 can take a panel LED.
- **Mounting tabs** with rubber grommets, or a pad of 3M Dual Lock, so the box is not hard-mounted
  to the frame.

## The wire end

The six screw terminals sit along one end of the board with their wire openings facing the end
wall. Options, best first:

1. **A bulkhead connector in the end wall** (Deutsch DTM, or a 12-way Superseal socket), with short
   pigtails inside to each terminal. The box comes off the bike with one unplug and the terminals
   are wired once. The one to use if boxes are ever made for other people.
2. **A cable gland** (one M16 or two M12) with the wires running straight through to the
   terminals. Cheap and sealed; removing the box means undoing screws inside.
3. **A hole lined up with each terminal opening.** Tidy-looking but fiddly, hard to seal, and the
   lid still has to come off to tighten the screws. Not recommended.

Whichever: leave **15 to 20 mm** between the front of the terminals and the inside of the end wall,
for the wires to bend into the openings.

## When the boards arrive

Measure, then model parametrically (OpenSCAD or similar) with wall thickness, clearances, rail fit
and wire-end style as settings, so the first test print can be tuned:

- Board outline and thickness, and where its edges sit in the rails.
- Height of C1, U2, the terminals and the headers above the board.
- Position of D3, J6 and the terminal openings.
