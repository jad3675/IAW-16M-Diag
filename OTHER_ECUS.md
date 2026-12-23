# Other ECUs and bikes

16M Diag is built and tested on the 1.6M Ducatis. Two other setups are in the app for anyone who
wants to try them, chosen in **Settings** (the gear by the connect buttons) under ECU while disconnected. Neither has been
tried on a bike from this app. A new install is set to the 1.6M Ducati, and for one nothing here
applies.

## MV Agusta fours

The 1.6M also ran the MV Agusta fours of the time: the F4 750, the Brutale 750 and 910, and the
first F4 1000s (later ones have a different ECU, which this app cannot talk to). It has to be a setting:
both MV chips read so far send the same wake-up bytes as a 916, and the part number they report
(61600272013) is one that at least one Ducati chip carries too, so nothing on the wire says for
certain which engine the ECU is on. Ducati 1.6M chips are no help either: some report 6160043100,
some that same 61600272013, and many tuned ones report blanks or the tuner's name. A new install is a 1.6M Ducati, and for a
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

The 1.5M ran the two-valve injected Ducatis of the same years: the 750 and 900 SS i.e. and the
Monster 900 i.e. (The ST2 has the 1.6M.) It answers reading requests the way a 1.6M does, but six
of its eight actuator test codes are different: the coils, clear faults and the tachometer each
sit one lower, and the horizontal injector moves to 86h. A 1.6M code sent to a 1.5M therefore runs
some other test. Choosing **Ducati 1.5M** in Settings makes the app send the 1.5M codes. This is
the one setting that changes what is sent.

What it rests on:

- The code table is from the author of ScanM16 and ScanM5x, who has run the 1.5M codes on an ECU.
- It agrees with the one 1.5M chip read here, a stock 2000 Monster 900 i.e. (the later "A8"
  version). That chip's request table has exactly those test codes, plus 8Dh for its mixture trim
  mode, and each handler does what the 1.6M's test of the same name does. It has no 84h, which the
  table gives as the canister purge valve, and no 8Eh.
- In that chip engine speed goes through the same arithmetic as on a 1.6M and the throttle sensor
  table is the same table, so readings are scaled the same way. The map grid on offer is that
  chip's, 1,000 to 8,400 rpm.
- Run in an emulator, that chip sends the 1.6M's six wake-up bytes, takes the same handshake and
  answers at the same speed. It answers every request the app makes. It has no entry for 0Ch to
  0Eh, 29h or 2Ah and stays silent when asked for them; the app never asks. Test mode works as on
  the 1.6M, each of the seven tests is acknowledged and drives an output of its own, and 84h and
  8Eh are not acknowledged and do nothing.
- Unlike the MVs, a 1.5M can be told apart: it reports its own part number, 6160051100 on the chip
  read, which none of some thirty 1.6M images looked at carries. If the ECU reports that number
  while the app is set to anything else, or a known 1.6M number (61600272013 or 6160043100) while
  the app is set to 1.5M, the app says so in red under the connect buttons and in the log. It
  does not switch by itself, and it does not block the tests. A chip that reports blanks or a
  tuner's name cannot be checked this way.

Not known or not done: nothing has been tried on a bike from this app; the earlier "A0" 1.5M of
1998 and 1999 has not been read and may differ; the throttle setup figures are hidden; and the
1.5M's software mixture trim (it has no screw) is not read or set. Through the daughter box the
tachometer test is refused, because the box only passes the 1.6M's test codes.
