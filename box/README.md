# Daughter box

A small ESP32 board that plugs into the bike's 3-pin diagnostic connector in place of the KKL
cable. It holds the conversation with the ECU itself and passes the results on by radio, so the
phone is no longer in the timing path and nothing hangs off its USB port.

**Status: designed and tested on a desk, not built.** Nothing here has been on real hardware. The
protocol engine passes its tests against the simulated ECU and the ESP32 build compiles; the
wiring has been checked against data sheets and nothing else.

## Where it stands

First milestone: ECU to the Android app over Bluetooth LE, no wideband.

| Piece | State |
|---|---|
| Wiring diagram and parts list | Done: [docs/hardware.md](docs/hardware.md) |
| Bluetooth link definition | Done: [docs/link.md](docs/link.md) |
| Protocol engine (announcement, handshake, polling, tests, 8E/8F refusal) | Done, tested against `SimEcu` |
| ESP32 build (UART, Bluetooth, pairing, status LED) | Compiles. Never run |
| App side: reading the box's frames (`BoxLink.kt` in `core/`) | Done, tested against the firmware |
| App side: Bluetooth transport, and the screens using it beside the cable | Not started |
| A box on a bench, then on the bike | Not started |

Later, in this order: a wifi web page for phones with no app, a wideband controller's 0 to 5 V
output through an external ADC (logged only, never fed to the ECU), serial output in AiM's
published format for a Solo DL.

## What the firmware does

- **Owns the timing.** It listens for the ECU's power-on announcement (`55 B0 80 80 80 85` on a
  996), sends `0F AA CC` at 1200 baud with 108 ms between bytes, then polls at 7812.5 baud. Each
  request goes out the moment the previous reply is in, which leaves about 1.5 ms to spare before
  the ECU's next 4.096 ms tick, so a request costs one tick. Against the simulator's tick that is
  30 samples a second; the phone on the cable manages about 15.
- **Does not depend on hearing the announcement.** If it boots too late to catch it, it handshakes
  anyway. If it restarts by itself, it first looks for an ECU still in diagnostic mode.
- **Stamps each sample** with its own microsecond clock at the first reply of that sample.
- **Sends raw ECU bytes**, not scaled values. What a byte means stays in `Model.kt`, in one place.
- **Finds the ECU again** after a loss (cranking on a weak battery, kill switch) without being asked.
- **Refuses 8Eh and 8Fh**, and every other test code the app does not list. See below.
- **Will not ask for test mode while the engine is turning.** It reads the ECU's own status first.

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

## Building and testing

No hardware needed for either of these.

    # the engine against the repo's simulated ECU, and the Kotlin end of the link (needs a C++ compiler;
    # skipped without one)
    ./gradlew :core:test --tests 'm16.core.BoxFirmwareTest'

    # the engine alone, in simulated time, no JVM
    cd box/firmware
    c++ -std=c++17 -O2 -I lib/m16box host/host_main.cpp lib/m16box/m16_box.cpp -o m16box-host
    ./m16box-host --selftest

For the ESP32, with [PlatformIO](https://platformio.org):

    cd box/firmware
    pio run                 # build
    pio run -t upload       # flash over USB
    pio device monitor      # what the box is doing, in words

Last compiled with platform `espressif32` 9.0.0 (Arduino core 4.0) and NimBLE-Arduino 2.6.0, both
pinned in `platformio.ini`. The image is 614 kB, 47% of the default partition.

## Layout

| Path | Contents |
|---|---|
| `firmware/lib/m16box/` | The protocol engine. Plain C++, no ESP32 in it: `m16_box.cpp` (a port of `Ecu16M.kt` and `LivePoller`), `m16_guard.h`, `m16_proto.h`. |
| `firmware/src/main.cpp` | ESP32 glue: UART2 to the line driver, Bluetooth, pairing, LED. |
| `firmware/host/host_main.cpp` | The engine built for a desk, for the tests above. |
| `docs/` | Hardware, link, wiring diagram. `tools/make_box_wiring.py` redraws the diagram. |

## Not yet known

Things only hardware can answer are listed at the end of [docs/hardware.md](docs/hardware.md).
One thing about a later milestone has been looked up and is worth knowing now: a web page served
by the box over wifi will work on an iPhone for live readings and ECU-only logging, but Safari
gives position and motion sensors only to pages loaded over HTTPS, which a box on its own wifi
cannot offer. So the iPhone page would have no GPS speed or track. Safari also has no Web
Bluetooth of its own (a third-party Safari extension adds it). Neither has been tried.
