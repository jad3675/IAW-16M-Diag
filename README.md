# 16M Diag

Android diagnostics and logging for the Weber-Marelli IAW 1.6M ECU as fitted to Ducati
(748, 916, 996 Biposto and relatives), with first, untried support for the MV Agusta fours that use it and for the 1.5M of the two-valve Ducatis. Plug a K-line cable into the phone and the bike and it reads
live data, reads and clears faults, runs the actuator tests, records rides to CSV, and shows where
on the fuel map the engine actually spends its time. A small box of your own making can take the
cable's place and add a wideband: see [Daughter box](#daughter-box).

No laptop, no Windows, no dongle licence.

## Screenshots

<p>
<img src="docs/screenshots/live.png" width="230" alt="Live data">
<img src="docs/screenshots/record.png" width="230" alt="Recording and the fuel map heat map">
<img src="docs/screenshots/surface.png" width="230" alt="3D view of measured injection">
</p>
<p>
<img src="docs/screenshots/throttle.png" width="230" alt="Throttle setup">
<img src="docs/screenshots/faults.png" width="230" alt="Faults">
<img src="docs/screenshots/tests.png" width="230" alt="Actuator tests">
</p>

## Status

A beta. If it fails to connect, send the Log tab's output: the raw handshake is recorded there for
exactly that reason.

Known issues:

- The ECU ignores test mode, and so fault clearing, while the engine is turning. Stop the engine
  first.
- Cranking on a weak battery can reset the ECU and drop the connection. The app tries to reconnect
  by itself for 90 seconds, and a recording in progress carries on with a gap.
- The battery fault means the ECU saw under 6.1 V or over 15.5 V. The ECU does not record which.

Known unknowns:

- Other makes that used the 1.6M (Moto Guzzi and others). The handshake should be the same, but
  what each value means and how it is scaled may not be. Untested; reports and logs are welcome.
- Whether a cable that leaves the L-line unconnected works at all. Probably not: the 1.6M listens
  on L and answers on K, and the diagnostic-tool forums say both lines are required. See
  [box/docs/hardware.md](box/docs/hardware.md#the-l-wire).
- Whether aftermarket chips that altered the firmware still answer diagnostics. One that changed
  only the tables does.
- Whether the ECU remembers that the mixture screw is in use across a key-off. Its code keeps the
  flag in EEPROM, but when it writes it has not been pinned down.
- The barometer's scale. Up to 0.8 the app took 3 mmHg a count and read about 55 mmHg low. It now
  takes the ECU's own stand-in for a failed sensor, 234 counts, as one standard atmosphere, which
  puts the one bike tried where its altitude says it should be. The phone's own barometer, shown
  beside it, is the check; nobody has reported one yet.
- The coil tests. They run, but nobody has watched a spark.
- Screen-off recording on Android 14 and later, which is strict about background services.

## What it does

| Tab | What you get |
|---|---|
| **Live** | RPM, throttle (volts and degrees), injector time, spark advance, water and air temperature, barometer (with the phone's own beside it, on phones that have one), battery. Smoothed so it can be read, with a Hold button. Behind each reading is a faint trace of its last minute; tap one for a large graph of the last one or five minutes, with engine speed behind it. The app keeps those five minutes whether or not a ride is being recorded. |
| **Record** | CSV logging with GPS speed and accelerometer, a heat map of time spent in each fuel-map cell, 3D map views, saved logs with street-map replay and log-to-log comparison. |
| **Faults** | Present and stored faults in plain words, with clear. Also checks the ECU's barometer against the phone's, which the ECU cannot do for itself. |
| **Tests** | Fuel pump, both injectors, both coils, tachometer. Throttle setup lives here too. |
| **Log** | Adapter, ECU part number, wake-up code, and the raw protocol trace. Shareable. |

### The mixture screw

A stock chip reads the mixture (CO) screw but gives no way to read it back: none of its 48
diagnostic requests returns it. The "throttle offset" on the Live tab is a different thing, a
correction to the throttle reading kept in the ECU's memory.

Nine of those 48 requests are spare in the 916 chips looked at so far, and a chip of your own can
point them at the screw. When the app finds a chip that does, the Tests tab gains a Mixture screw
card: position, whether the ECU is taking any notice of it, and what it adds to or removes from
injector time. The ECU ignores the screw until it has been turned by a sixteenth of its travel
since key-on, which is why a small tweak can appear to do nothing.

### Chip extensions

Everything above works on a stock chip, and always will. A chip of your own can report more, and
the app looks for it at every connection: if it finds the mark, the extra readings appear; if not,
nothing changes.

- **Version 1** points the nine spare requests at the mixture screw, as above.
- **Version 2**, the diagnostic extension, does the same and also makes the ECU answer requests 31h
  to 4Fh, by moving its request table into empty space and making it longer. Two instructions
  change, no code is added, and nothing the engine sees is touched. A features byte at 31h says
  what the chip reports above 30h.

So far that is the coils. The ECU does not use a fixed dwell. It starts from a table by battery
voltage, then times how long each coil takes to reach its current limit and lengthens or shortens
that coil's dwell, between 0.8 and 1.6 times the table, to cover it. With the coil readout the
Tests tab gains an Ignition coils card (dwell, charge time and how far each coil's dwell has moved)
and the log gains four columns. Useful after fitting different coils. Which coil drives which
cylinder is not yet known.

- **Version 3** adds a stream. Asked for, the ECU moves its serial line to 250,000 baud and sends
  a frame of 31 values every 16.4 ms without being asked: about 60 complete samples a second,
  against roughly 15 by polling, and every value in a frame taken at the same instant. It carries
  the vertical cylinder's injector time too, which no stock request returns. The app keeps it
  going with a byte every half second; if the app goes away the ECU stops by itself after two
  seconds, and a key-off always starts it at the stock speed. Faults and actuator tests stop the
  stream, use the normal requests, and the stream starts again afterwards. If the cable cannot
  hold 250,000 baud, the app says so in the log and polls instead.
- **Version 4** puts the vertical cylinder's injector time on requests 3Fh and 40h as well, so a
  chip that cannot stream over a given cable still reports it; the app reads it a few times a
  second while polling. A stock chip has no request for it at all: the stock table points at the
  horizontal injector only, so on a stock chip the vertical cylinder is blank in the app and in
  the log.

The patch scripts are not in this repository, and neither are chip images.

### Other bikes: MV Agusta fours

The 1.6M also ran the MV Agusta fours of the time: the F4 750, the Brutale 750 and 910, and the
first F4 1000s (later ones have a different ECU, which this app cannot talk to). The app has a
**Bike** choice under the Cable and Box buttons, shown while disconnected. It has to be a choice:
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

### Other ECUs: the 1.5M

The 1.5M ran the two-valve Ducatis of the same years (750 and 900 SS i.e. and relatives). It wakes
up and answers reading requests the way a 1.6M does, but six of its eight actuator test codes are
different: the coils, clear faults and the tachometer each sit one lower, and the horizontal
injector moves to 86h. A 1.6M code sent to a 1.5M therefore runs some other test; 84h, which
clears faults on a 1.6M, opens the canister purge valve on a 1.5M. Choosing **Ducati 1.5M** in the
Bike row makes the app send the 1.5M codes. This is the one setting that changes what is sent.

The code table is from the author of ScanM16 and ScanM5x, who has run the 1.5M codes on an ECU.
Nothing about the 1.5M has been read from a chip or tried from this app, so: readings are scaled
as on a 1.6M and may be off, the map grid on offer is a 1.6M one and its cells are not the bike's,
the throttle setup figures are hidden, and the 1.5M's software mixture trim (it has no screw) is
not read or set. Through the daughter box the tachometer test is refused, because the box only
passes the 1.6M's test codes.

### Logging

One CSV row per ECU sample, about 15 a second on the cable (about 60 from a chip that streams). Columns:

    time_s, rpm, tps_raw, tps_deg, inj_ms, advance_deg, water_c, air_c, baro_mmhg, battery_v,
    fgstat_hex, rpm_cell, tps_cell, gps_kmh, rpm_per_kmh, gps_lat, gps_lon, gps_acc_m,
    accel_x, accel_y, accel_z, phone_baro_mmhg, mix_screw, baro_raw, lambda_1, lambda_2, wb1_v, wb2_v,
    coil1_dwell_ms, coil2_dwell_ms, coil1_charge_ms, coil2_charge_ms, inj_vert_ms

- Engine speed, throttle and injector time are fresh in every row, spark advance in every other row,
  and the slow values (temperatures, barometer, battery) about once a second.
- `rpm_cell` and `tps_cell` place the sample on the 16 x 16 fuel map.
- `rpm_per_kmh` is constant in any one gear, so it tells you the gear without a gear sensor.
- `baro_raw` is the pressure reading as the ECU sent it, so a log stays usable if the scale is
  ever corrected again.
- `lambda_1`, `lambda_2`, `wb1_v` and `wb2_v` are the daughter box's two wideband inputs: lambda
  by the calibration chosen in the app, and the volts it was worked out from, so a log stays
  usable if the calibration was wrong. Empty on the cable. A lambda reading describes fuel
  injected a few tenths of a second earlier; the log does not shift it.
- `mix_screw` is the mixture screw's position, 128 being the middle. It is empty unless the chip in
  the ECU has been changed to report it: see below.
- `coil1_dwell_ms` to `coil2_charge_ms` are each coil's dwell and charge time, read every couple of
  seconds. Empty unless the chip carries the coil readout: see Chip extensions.
- `inj_vert_ms` is the vertical cylinder's injector time. Only a streaming chip sends it.
- `phone_baro_mmhg` is the phone's own barometer: true local pressure. Not every phone has one, and
  the column is empty on those that do not. The log viewer turns it into height above the start
  and road gradient. A phone out in the airflow reads high at speed, so compare it with the ECU's
  figure at a standstill.
- Injector time is the horizontal cylinder's. The stock protocol does not expose the vertical one.
- Logs are saved in the app's own folder. Share them, or copy them to Downloads, from the Record tab.
- A log records where the bike was, to the metre, including where the ride started. Share and
  Save both ask whether to include position. Without it the two position columns are left empty
  in the copy that leaves the app; road speed and everything from the ECU stay.

### Map views

- **Heat map.** Time spent in each cell, with the live cell outlined and the most used cells listed.
- **3D.** Surfaces you can turn by dragging, with the engine's live position marked. Besides the
  chip's own fuel and spark maps, it can show what was *measured* in each cell while the engine ran:
  mean injector time and mean spark advance. Those build up from live data alone, so they work on a
  chip nobody has ever read.
- **Street map.** A saved log's GPS track on OpenStreetMap, coloured by speed, RPM or throttle.
- **Compare.** Two logs set against each other cell by cell: percent change in injector time and
  degrees change in spark, with a warning when the two rides were at different engine temperatures.

### Chip images

The map grid needs to know the chip's breakpoints. Three grids are built in (916, 748, 996), and
chips vary, so for an exact match load an EPROM dump of the chip that is in the ECU: **Record,
Load image**, then pick a 32 or 64 kB `.bin`.

- Breakpoints, the throttle lookup, and the fuel and spark maps are read from the image.
- The Fuel map and Spark map views on the Record tab stay off until an image is loaded, because
  the app carries no table values of its own.
- Map values are only shown if they behave like a map. An unfamiliar firmware layout loads with
  breakpoints only, never with nonsense numbers.
- Blank dumps and files damaged by being handled as text (no zero bytes anywhere) are refused, with
  the reason.
- The image never leaves the phone. No fuel or spark values ship with the app.

### Throttle setup

- The sensor as the ECU sees it, in millivolts and degrees.
- A check of the 150 mV closed-throttle baseline. The ECU reads in steps of about 20 mV, so this
  confirms you are on the right step; a multimeter across ECU pins 16 and 30 is still needed for
  the last few millivolts.
- The idle position against the figure for your bike (916, 748 and its market variants, 748R, 996,
  ST4), in millivolts and degrees.
- A sweep test that flags readings jumping out and straight back, the mark of a worn sensor track or
  a poor connection.

## Log viewer

Recorded rides open on a big screen at <https://jad3675.github.io/IAW-16M-Diag/>. It shows the
traces against time, the ride on a street map coloured by speed, engine speed or throttle, and
where on the fuel map grid the engine spent its time, with one cursor tying the three together.
Drag across a stretch of the traces to zoom into it. Road speed and temperatures switch
between km/h and °C or mph and °F; the log itself is always metric. The grid
also turns into a 3D surface of time, injector time or spark advance per cell.

Open a chip image and the page will also **run it**. It carries a small 68HC11 emulator and
enough of the ECU's surroundings to boot the chip's own program in your browser, feed it sensor
readings, and read off what it works out:

- **At one operating point.** Set engine speed, throttle, temperatures, air pressure and battery,
  and get injector time and spark advance as that chip computes them, with each correction shown.
- **Two chips side by side** at the same point, with the difference.
- **A recorded ride.** With a log open as well, the ride is run through the chip and its answer
  is drawn over what the ECU reported. Where the two part company, the chip in the ECU is not
  the one you opened, or a sensor is telling the ECU something the log does not show.

What it is and is not:

- It runs code from the file you open. The page itself holds no ECU code.
- It knows the two program builds found in 916 chips, which some 748 chips share. Anything else
  (996, 748R, P8) is refused until it has been mapped, not guessed at.
- Timing is not modelled. There is no crank signal and no injection scheduling, so the figures
  are what the ECU would report over the diagnostic plug, not what reaches the injector.
- It has been checked against one bike, at idle and in a short part-throttle hold, where it
  agreed with the ECU's own figures to about one and a half percent. Not on the road, not at
  full load. Treat it as a way to understand a chip, not as a dyno.

It is a static page in `docs/`. The log is read by your own browser and is not uploaded anywhere;
the map tiles from OpenStreetMap are the only thing it fetches.

It also opens a chip image (a 32K or 64K dump of the ECU's EPROM), the same way and just as
privately, and then:

- draws the chip's fuel and spark tables flat or in 3D, with a dot on every cell the ride used.
  The fuel table is shown as injector time in milliseconds, using the chip's own scale factor;
- draws the vertical cylinder's offset from the horizontal, in milliseconds, including on builds
  that keep a complete second fuel map in its place;
- lists the warm-up and start enrichment tables against water temperature, as multipliers on fuel;
- reads 748R-family images, whose spark map sits further on than in the 916 and 996;
- places samples on the chip's own breakpoints and throttle table instead of a built-in grid;
- shows spark advance against the table: each sample's logged advance less what the table gives
  at that exact engine speed and throttle, averaged per cell;
- shows fuel against the table. The table is in its own units and the log is in milliseconds with
  the ECU's corrections on top, so it fits a straight line through the ride and colours each cell
  by how far it sits from that line;
- splits either comparison into cold and warm running (water under or over 70 °C), which pulls
  the warm-up enrichment out on its own;
- with a second chip image open, shows what changed between the two: fuel as a percentage,
  spark in degrees and vertical offset in milliseconds, second chip against first, with the
  ride's cells dotted on top, and the temperature tables side by side;
- says whether the image's checksum agrees with its contents, and refuses blank or text-damaged
  dumps with the reason.

It also edits. In the Chip view, drag across cells of the fuel, spark or vertical offset table and
nudge them by a percent, half a degree or a step. "Your changes" shows the edited image against
the one you opened, undo steps back, and the download is a complete image ready for a programmer
or a ROM emulator. If the image you opened had a checksum that agreed with its contents, the
download's is fixed to agree too; if it never did, it is left alone.

An edited image changes the fuel and spark an engine gets. The page can tell you what you changed
and where you ride; it cannot tell you whether the result is safe for the engine. Keep the original.

This project ships no chip images and no table values. Bring your own.

To run it locally: `python3 -m http.server --directory docs`. Its arithmetic is checked by
`node docs/test/log.test.js` and `node docs/test/chip.test.js`.

A log made through the daughter box with a wideband on it also gets lambda traces, and lambda
averaged in each cell of the grid.

## Daughter box

A small ESP32 board that takes the cable's place on the 3-pin plug, holds the ECU conversation
itself and sends the results to the phone over Bluetooth. Tap **Box** instead of **Cable**. It can
also log one or two wideband controllers beside the ECU's values, serve a web page to a phone
with no app, and feed an AiM logger.

It has been designed, written and tested against the simulated ECU, the app included. **Nobody
has built one yet**, so everything about it on real hardware is unknown. Wiring diagram, parts
list, firmware and the list of unknowns are in [box/](box/README.md).

With a wideband on the box, the Live tab shows lambda, the log gains four columns, and the Record
tab's 3D view and the log viewer can show measured lambda in each fuel-map cell. Choose the
controller on the Tests tab. The readings are logged only. Nothing about them is sent to the ECU.

## What you need

- An Android phone or tablet, Android 8.0 or later, with USB host (OTG) support.
- A **KKL 409.1 USB cable with a genuine FTDI chip.** The ECU talks at 7812.5 baud, which FTDI
  adapters can produce and most CH340 and similar clones cannot. The app warns if the adapter is
  not FTDI.
- A **Fiat 3-pin diagnostic adapter** (OBD2 socket to the 3-pin plug plus battery clips).
- A USB-C or micro-USB OTG adapter for the phone.

Or, in place of the last three, a [daughter box](#daughter-box) and a phone with Bluetooth LE.

## Using it

1. Connect cable, adapter and battery clips. Plug into the phone. The clips matter: a K-line
   adapter's line driver runs from the bike's battery, not from USB. Without them the app reports
   that the adapter cannot hear itself.
2. Open the app and tap **Cable**. Allow USB access when asked.
3. If the ECU does not answer at once, the app asks you to switch the ignition off, wait five
   seconds, and switch it on with the kill switch at RUN. The ECU announces itself at power-on and
   the app answers. If the fuel pump does not prime at key-on, the ECU is not running and nothing
   will answer: look at the battery, the ECU plug and the chip before the cable.
4. For logging, tap **Record**. The first time, Android asks for location (for GPS speed) and
   notification permission. Declining location still records, without GPS columns.

Actuator tests only run with the engine stopped, and the ECU resets itself afterwards, so expect
the fuel pump to prime again when a test ends.

### Updates

Once a day, when it is opened, the app asks GitHub whether a later release exists, and says so in a
line under the connection bar if there is one. "Get" opens the release page in the browser; the
app does not download or install anything itself. "Skip" silences that version. To ask straight away, use "Check for updates" on the Log tab; that reports a skipped version too, since tapping it is asking. The request
carries nothing about the phone, the bike or the logs, and with no network the app simply does not
ask.

## Safety

- Coil tests fire the ignition. Keep hands and fuel vapour away from plugs and leads.
- Injector tests squirt whatever pressure is left in the rail.
- The app does not write maps, trims or any other setting to the ECU. Clearing stored faults is the
  only thing it changes.
- Mount the phone before riding. Do not operate it on the move.

## Building

Requires JDK 17 or later and the Android SDK (platform 35).

    ./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug

The APK lands in `app/build/outputs/apk/debug/`.

**Signing.** With no configuration the build uses the standard Android debug key. To sign with your
own key, create `keystore.properties` in the project root (it is git-ignored):

    storeFile=/path/to/your.jks
    storePassword=...
    keyAlias=...
    keyPassword=...

Keep the same key across releases, or users will have to uninstall before updating.

### Tests

- `:core:test` covers the protocol against a simulated ECU: handshake with and without line echo,
  waiting for key-on, live data, fault decoding, actuator tests, logging, map lookups, chip image
  parsing, the sweep analysis and log comparison.
- `:app:testDebugUnitTest` launches the real app on a simulated Android (Robolectric), runs a
  session, records logs and opens every screen. It exists to catch start-up and drawing crashes
  without a phone.

- `:core:test` also builds the daughter box's firmware for the desktop and runs it against the same
  simulated ECU, if a C++ compiler is on the path, and `:app:testDebugUnitTest` then runs a whole
  session of the app through it. Without a compiler those tests are skipped. They run in real
  time, so `:core:test` takes about three minutes.

If Robolectric cannot download its Android runtime by itself, set `ROBOLECTRIC_DEPS` to a folder
holding the `android-all-instrumented` jars and it runs offline.

### Layout

| Path | Contents |
|---|---|
| `core/` | Plain Kotlin, no Android. Protocol (`Ecu16M`), scaling and fault tables (`Model`), logging (`Logging`), map grid and chip images (`MapGrid`), analysis (`Analysis`, `Track`). |
| `core/src/testFixtures/` | The simulated ECU. Used by the tests, not shipped in the app. |
| `app/` | Compose UI, USB transport, phone sensors, recording service. |
| `box/` | The daughter box: hardware notes, link definition, ESP32 firmware and its wifi page. |

## Protocol

For anyone writing their own tool, this is what the app does on the wire.

1. At power-on the ECU sends six bytes at 1200 baud: 55h, four key bytes, and a checksum (the sum of
   the first five). A 996 Biposto sends `55 B0 80 80 80 85`.
2. The tester sends `0F AA CC` at 1200 baud. The ECU accepts a gap of roughly 85 to 131 ms between
   bytes and nothing else. The app uses 108 ms.
3. The ECU switches to 7812.5 baud, 8N1.
4. A request is a single byte, 01h to 30h (to 4Fh on a chip with the diagnostic extension; a stock
   chip ignores anything above 30h). The reply is a single byte. No framing, no checksum. On a
   single-wire K-line the tester also reads back its own byte; the app detects that during the
   handshake.
5. AAh enters test mode, refused while the engine turns. The ECU echoes AAh, then echoes the test
   code (80h to 87h), runs it, and sends FFh for pass or EEh for a detected fault. FFh during a test
   cancels it. FFh afterwards leaves test mode and the ECU warm-resets.

Codes 8Eh and 8Fh reset the ECU on Ducati firmware. The app cannot send them.

On a chip with version 3 of the extension, 50h starts the stream: the ECU answers 5Ah, then moves
to 250,000 baud and sends `A5 n seq values... sum` every 16.4 ms, where n is the number of values
(31) and sum is the low byte of the total of everything before it. 52h keeps it going (at least
every two seconds), 51h stops it; both are only heard in the gap after a frame. The value order is
`Stream.FIELDS` in `Model.kt`.

Two details that are easy to get wrong:

- **Temperatures use an offset of 55**, per the Ducati firmware. The Fiat 16F paperwork says 40.
- **16-bit values are served one byte per request, straight from RAM**, so the two halves can come
  from different moments. At high RPM that is an error of 15% or more. The app reads the high byte
  again after the low byte and re-reads if it moved.

Request codes and scaling are in `core/src/main/kotlin/m16/core/Model.kt`.

## Sources and credits

- Fiat's "IAW 16F Technical Information" document for the diagnostic protocol.
- TheDarkWraith's commented disassembly of the 996 Biposto firmware, published with his
  Weber-Marelli 1.6M ECU Editor/Viewer, for how the Ducati firmware actually behaves. This project
  would not exist without that work.
- Brad Black's throttle body setup notes at bikeboy.org for the idle settings by model and the
  setting sequence. His millivolts-to-degrees rule matches the firmware's lookup table to within
  one ADC step.
- [usb-serial-for-android](https://github.com/mik3y/usb-serial-for-android) for the USB serial drivers.
- [osmdroid](https://github.com/osmdroid/osmdroid) and OpenStreetMap contributors for the street map.

No code from other diagnostic tools is used here.

The street map uses OpenStreetMap's public tile servers, which are meant for light use. A fork
with many users should point at its own tile provider.

The made-up ride the viewer's tests run on (`docs/test/ride-fixture.csv`) follows the centre line of the Mugello circuit from Tomislav Bacinger's
[f1-circuits](https://github.com/bacinger/f1-circuits) (MIT); everything else in it is invented.

The log viewer carries its own copies of [Leaflet](https://leafletjs.com) (BSD 2-Clause) and the
Barlow typeface (SIL Open Font Licence); their licence files sit beside them in `docs/`.

## Licence

MIT. See [LICENSE](LICENSE). The libraries it builds on keep their own licences:
usb-serial-for-android is MIT and osmdroid is Apache-2.0.

## Disclaimer

This is an independent hobby project. It is not affiliated with or endorsed by Ducati or Marelli.
You use it on your own motorcycle at your own risk.
