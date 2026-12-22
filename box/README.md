# Daughter box

A small ESP32 board that plugs into the bike's 3-pin diagnostic connector in place of the KKL
cable. It holds the conversation with the ECU itself and passes the results on by radio, so the
phone is no longer in the timing path and nothing hangs off its USB port. It can also log one or
two wideband controllers beside the ECU's values, serve a web page to a phone with no app, and
feed an AiM logger.

**Status: designed, written and tested on a desk. Boards ordered, not yet built or powered.** Two
rev B boards, fully assembled, were ordered from JLCPCB on 2026-12-14. Nothing here has been on
real hardware yet. The protocol engine and both ends of the Bluetooth link pass their tests against the
simulated ECU, and the ESP32 build compiles. The wiring has been checked against data sheets and
nothing else. The parts of the firmware that touch hardware (UART, ADC, radio) and the app's
Bluetooth code have never run.

## Where it stands

| Piece | State |
|---|---|
| Wiring diagram and parts list | [docs/hardware.md](docs/hardware.md) |
| Bluetooth link definition | [docs/link.md](docs/link.md) |
| Protocol engine: announcement, handshake, polling, tests, 8E/8F refusal | Tested against `SimEcu` |
| Wideband: two differential inputs, calibration held in the box | Engine and link tested; the ADC driver has never run |
| AiM output, `PROT_UART` | Packets tested against AiM's document; never on a logger |
| Wifi page and first-run setup | Page logic and the setup rules tested, and a log saved from the page opens in the viewer; never served from a board |
| App: Box button, session through the box, lambda on the Live tab, in logs and by map cell | Tested through the real firmware built for the desktop; the Bluetooth layer itself has never run |
| Printed circuit board | Rev B, assembled complete by JLCPCB. Ordered 2026-12-14: 5 boards, 2 assembled. [pcb/](pcb/README.md) |
| K and L lines | Researched: the 1.6M listens on L and answers on K, and diagnostic tools need both connected. The board drives both. [docs/hardware.md](docs/hardware.md#the-l-wire) |
| Case | Planned, not drawn: printed ABS or ASA, see [docs/enclosure.md](docs/enclosure.md) |
| A box on a bench, then on the bike | Waiting for boards. First power-up steps in [docs/hardware.md](docs/hardware.md#rev-b-board-first-power-up) |

## What the firmware does

- **Owns the timing.** It listens for the ECU's power-on announcement (`55 B0 80 80 80 85` on a
  996), sends `0F AA CC` at 1200 baud with 108 ms between bytes, then polls at 7812.5 baud. Each
  request goes out the moment the previous reply is in, which leaves about 1.5 ms to spare before
  the ECU's next 4.096 ms tick, so a request costs one tick. Against the simulator's tick that is
  30 samples a second; the phone on the cable manages about 15.
- **Does not depend on hearing the announcement.** If it boots too late to catch it, it handshakes
  anyway. If it restarts by itself, it first looks for an ECU still in diagnostic mode.
- **Stamps each sample** with its own microsecond clock at the first reply of that sample. The app
  uses that clock for row times, so radio delay does not smear a log.
- **Sends raw ECU bytes** to the app, not scaled values. What a byte means stays in `Model.kt`.
  For the page and the AiM stream the box has to scale for itself (`m16_scale.h`); a test checks
  that file against the app's, value by value.
- **Finds the ECU again** after a loss (cranking on a weak battery, kill switch) without being asked.
- **Refuses 8Eh and 8Fh**, and every other test code the app does not list. See below.
- **Will not ask for test mode while the engine is turning.** It reads the ECU's own status first.
- **Logs wideband voltages and nothing more.** They ride beside each sample. Nothing about them
  goes to the ECU.

### The line guard

Every byte the box sends to the ECU goes through one function, `Box::put`, which asks
`LineGuard::allowed`. What it lets through:

| When | Bytes |
|---|---|
| 1200 baud | `0F`, `AA`, `CC` |
| 7812 baud, polling | `01` to `30`, and `AA` to enter test mode |
| Test mode entered | `80 81 82 83 84 86 87`, and `FF` to leave |
| Test running | `FF` to cancel |

8Eh and 8Fh are excluded twice: they are not in the test list, and the guard rejects them by name
before it looks at any list. `static_assert`s in `m16_guard.h` fail the build if an edit ever lets
them through. The tests then check the line itself: every byte that reaches the simulated ECU,
with a phone sending random commands, is compared against an allow-list written separately in the
test.

## Using it

**First, once: set it up.** A new box has its wifi on and takes no commands. Join the network
named `16M Box` and four characters with the password `16m-setup`, and open `http://192.168.4.1/`.
It shows one page, which asks for a six-digit code and, if you like, a name. Save, and the box
restarts as yours. That code is its Bluetooth passkey, and its wifi password is `16m-` followed
by the code. Write it on the box.

Until that is done the default password guards nothing that matters: the box shows readings and
refuses tests, fault clearing and calibration, over any link. The app says so, and how to fix it,
instead of asking for a passkey that does not exist yet.

**The app.** Ignition on, tap **Box**. The first time, Android asks for the passkey: the code you
chose. After that the app is the same as on the cable. On the desk the box gives it twice the
sample rate.

**Wideband.** On the app's Tests tab, choose the controller on each input: AEM X-Series, Innovate
at its factory setting, or two points from any other controller's manual. The app sends the choice
to the box, which keeps it for the page and the AiM stream. Lambda shows on the Live tab, goes
into the log as `lambda_1` and `lambda_2` with the raw volts beside them, and fills a map of
measured lambda by fuel-map cell. A voltage outside the controller's calibrated span is logged as
volts with no lambda, since controllers park their output there to say "not ready".

**The wifi page.** At the same address once the box is set up. Live readings, and a Record button
whose log saves in the app's format. It cannot offer GPS speed or a track: Safari and Chrome give
position and motion sensors only to pages loaded over HTTPS. Reading only; tests and fault
clearing stay in the app. A short press of the board's BOOT button turns the wifi off or on, and
the box remembers.

**AiM.** In Race Studio set the ECU to manufacturer `AIM`, model `PROT_UART`. The box sends engine
speed, throttle angle and lambda ten times a second, battery five times, water and air
temperature twice. Throttle angle comes from the stock sensor characteristic, not from a chip
image. Nothing is sent while the box has no ECU, so the logger shows the channels as lost and
not frozen.

### Flashing and testing a new board

`16M-Box-Tool.exe` in Windows does both, with the firmware packed in: see [tool/](tool/README.md).
It checks the K driver, the ADC and the radios by itself, then walks through what needs a meter, a
jumper or a pair of eyes.

### Updating the firmware

The first load goes in through J5. From firmware 0.4 on, the rest can go over the box's own wifi:

1. Build it with `pio run`. The file is `box/firmware/.pio/build/box/firmware.bin`. Have it on the
   phone or computer before joining the box's wifi, which has no internet.
2. Join the box's wifi, open `http://192.168.4.1/update`, choose the file, tap Update. Engine off.
3. Leave the power on until the page says it is done: a restart, then about 15 seconds.

Or, from a computer on the box's wifi:

    curl -H "X-16M-Update: 1" --data-binary @firmware.bin http://192.168.4.1/update

The new image goes into a second slot and the running one is left alone. The box checks that the
file is its own firmware, that all of it arrived and that its checksum is right, and only then
switches. The new firmware is on trial until its wifi page has been up and the box has run for 15
seconds; if it crashes or loses power before that, the bootloader starts the old one again. Settings
and paired phones are kept. It refuses while the engine is turning, while a test is running, and
on a box that has not been set up. Whoever has the wifi password can update the box.

An update that settles but breaks the wifi page later still needs J5.

**BOOT button.** Short press: wifi page on or off. Held five seconds: forget every paired phone,
the code and the name, and go back to being a new box. That is also the way back in if the code
is lost. Press it after the board has started, not while it is powering up.

## Building and testing

No hardware needed for any of these.

    # the engine and both ends of the link against the repo's simulated ECU (needs a C++ compiler;
    # skipped without one)
    ./gradlew :core:test

    # the engine alone, in simulated time, no JVM
    cd box/firmware
    c++ -std=c++17 -O2 -I lib/m16box host/host_main.cpp lib/m16box/m16_box.cpp -o m16box-host
    ./m16box-host --selftest

    # the wifi page
    node box/firmware/web/page.test.js

For the ESP32, with [PlatformIO](https://platformio.org):

    cd box/firmware
    pio run                 # build
    pio run -t upload       # flash over USB
    pio device monitor      # what the box is doing, in words

Last compiled with platform `espressif32` 9.0.0 (Arduino core 4.0) and NimBLE-Arduino 2.6.0, both
pinned in `platformio.ini`. The image is 1.26 MB, which needs the `min_spiffs` partition layout
the project selects.

## Layout

| Path | Contents |
|---|---|
| `firmware/lib/m16box/` | Plain C++, no ESP32 in it. `m16_box.cpp` is the protocol engine, a port of `Ecu16M.kt` and `LivePoller`. `m16_guard.h` is the line guard, `m16_proto.h` the link, `m16_scale.h` the scaling, `m16_aim.h` the AiM stream, `m16_text.h` the page's line format. |
| `firmware/src/main.cpp` | ESP32 glue: UART2 to the line driver, the ADC, Bluetooth, wifi, the AiM UART, LED and button. |
| `firmware/web/` | The wifi pages (readings, setup, update), embedded in the firmware as they stand. |
| `firmware/host/host_main.cpp` | The engine built for a desk, for the tests above. |
| `tool/` | The flashing and bench-test program, a Python package, and `build.py` that packs it into an exe. |
| `docs/` | Hardware, link, wiring diagram, enclosure. `tools/make_box_wiring.py` redraws the diagram. |
| `pcb/` | KiCad 9 schematic and board, Gerbers, JLCPCB order files, parts list, and the scripts that build them. |

## Not yet known

Only hardware can answer these. The first five are in the table at the end of
[docs/hardware.md](docs/hardware.md).

- Whether the box boots in time to hear the announcement, keeps step with the ECU's tick on a real
  UART, connects at all, and survives cranking. Whether K alone would do is a separate question:
  the box drives L as well, and every source found says L is required.
- Whether Bluetooth holds from where the box sits with the engine running, and whether wifi and
  Bluetooth share the one radio well enough to run both at once.
- Whether an update over wifi goes through on a real board. The upload rules pass their tests, and
  the slot switch and the fall-back after a crash or a power cut were run in an ESP32 emulator, but
  the emulator has no wifi.
- Whether an iPhone stays joined to a network with no internet behind it without being told to.
- Whether pairing behaves as written on your phone. Android's handling of a first write to a
  protected characteristic varies between versions.
- The wideband reading against a meter. The dividers are 0.1% parts but nothing has been calibrated.
- Mixture lag. A lambda reading describes fuel injected some tenths of a second earlier, further
  back at low speed. The log does not shift it; the per-cell lambda map is honest in steady running
  and smeared in transients.
