# Other ECUs and bikes

16M Diag is built and tested on the 1.6M Ducatis. Two other setups are in the app for anyone who
wants to try them, chosen in **Settings** (the gear by the connect buttons) under ECU while disconnected. Neither has been
tried on a bike from this app. A new install is set to the 1.6M Ducati, and for one nothing here
applies.

## MV Agusta fours

The 1.6M also ran the MV Agusta fours of the time: the F4 750, the Brutale 750 and 910, and the
first F4 1000s (later ones have a different ECU, which this app cannot talk to). It has to be a setting:
both MV chips read so far give the same wake-up bytes and the same part number as a 916, so
nothing on the wire says which engine the ECU is on. A new install is a 1.6M Ducati, and for a
Ducati nothing changes.

What the MV setting is built on is a reading of two chips, an F4 750 race chip and a Brutale 910 R
chip, run in an emulator, not a bike:

- The request table has the Ducati layout slot for slot, and the ECU answers the same handshake
  and the same requests at the same speed. Nothing different is sent to an MV.
- Engine speed is timed over the same half turn of the crank and reaches the map through the same
  arithmetic, and the chips' rpm breakpoints come out as believable axes (900 to 13,800 on the
  750, 900 to 12,500 on the 910), so rpm is scaled as on a Ducati. Injector time, advance, battery
  and the throttle sensor table are the same too.
- The eight actuator tests have the same codes. The setting renames them: the ECU has two injector
  outputs and two coil outputs, and on a four each serves more than one cylinder.
- The two chips drive the same outputs. The 910 program can put two of them to other uses, and one
  of those is probably the engine brake valve: a table that is on at closed throttle across the
  rev range, with on and off delays, on the output that is the fault lamp on the 750. Both are
  switched off in the chip read (their rpm threshold is 16,000), and neither has a test or a fault
  bit, so the app has nothing to show for them. An F4 1000 chip would say which one is the valve.
- The fan switches on at 97 °C and off at 92 °C when read with the temperature offset the app
  uses, which is some evidence the MV temperature readings are right.
- There is a map grid for each of the two. Loading an MV chip image gives its breakpoints; its
  fuel and spark values are not read yet.

Not known until someone tries it on a bike: which cylinders each injector and coil output serves,
whether the air pressure reading uses the Ducati scale (the MV chips pass the raw sensor reading
through and never flag it as faulty), and the F4 1000, of which no chip has been read. The
throttle setup screen shows the reading but not the Ducati setting figures. Chip extensions and
the web viewer are Ducati-only for now. If you try it on an MV, a shared log and the Log tab's text
are what would settle these.

## Ducati 1.5M

The 1.5M ran the two-valve Ducatis of the same years (750 and 900 SS i.e. and relatives). It wakes
up and answers reading requests the way a 1.6M does, but six of its eight actuator test codes are
different: the coils, clear faults and the tachometer each sit one lower, and the horizontal
injector moves to 86h. A 1.6M code sent to a 1.5M therefore runs some other test; 84h, which
clears faults on a 1.6M, opens the canister purge valve on a 1.5M. Choosing **Ducati 1.5M** in
Settings makes the app send the 1.5M codes. This is the one setting that changes what is sent.

The code table is from the author of ScanM16 and ScanM5x, who has run the 1.5M codes on an ECU.
Nothing about the 1.5M has been read from a chip or tried from this app, so: readings are scaled
as on a 1.6M and may be off, the map grid on offer is a 1.6M one and its cells are not the bike's,
the throttle setup figures are hidden, and the 1.5M's software mixture trim (it has no screw) is
not read or set. Through the daughter box the tachometer test is refused, because the box only
passes the 1.6M's test codes.
