# 16M Box Tool

Flashes a new daughter box through J5 and bench-tests it. Windows, one file, nothing to install:
double-click `16M-Box-Tool.exe` for the window, or give it a command in a terminal.

    16M-Box-Tool ports
    16M-Box-Tool flash [--port COM5] [--erase] [--file firmware.bin] [--baud 115200]
    16M-Box-Tool test  [--port COM5] [--auto] [--report results.txt]
    16M-Box-Tool log   [--port COM5]

The exe is not signed, so Windows may say it does not know it: More info, Run anyway.

## Wiring

12 V into J1, no bike. A 3.3 V USB-serial adapter to J5: GND to pin 1, adapter RX to pin 2,
adapter TX to pin 3, and its VCC left off. Pin 1 is at the antenna end.

## What the test covers

| Check | How | Covers |
|---|---|---|
| Box answers | by itself | module, flash size, firmware version |
| Wideband ADC | by itself | U3, I2C pull-ups |
| K driver, echo and levels | by itself | U1, R1: bytes out and back at both speeds |
| Wifi and Bluetooth | by itself | the box's network is up, it can hear others, Bluetooth is advertising |
| Supplies | meter | U2, D1, D2 |
| K and L high, then low | meter | R1, R3, JP3, JP4, and **U5, the L driver, which the box cannot hear** |
| LED, BOOT button | look, press | D3, SW2 |
| Wideband inputs | one jumper, 3.3 V from J5 pin 6 to each of four terminals in turn | R4 to R11 |
| AiM output | meter | U4 and its capacitors; the resting level only, not the data |
| Wifi seen by a phone | phone | antenna |

Not covered: a real ECU, and J6's button and LED.

The test uses the firmware's bench mode (0.5 and later), lines beginning with `@` on the serial
port. It stops the ECU conversation, refuses to start while an ECU is answering, sends nothing the
line guard would not let through, and ends by itself two minutes after the last command.

## Building the exe

On Windows, after `pio run` in `../firmware`:

    pip install -r requirements.txt pyinstaller
    python build.py

`python -m boxtool` runs it from source once `build.py` has gathered the firmware, and
`python -m unittest` runs its tests.

The code here is MIT like the rest of the repo. The exe also contains Espressif's
[esptool](https://github.com/espressif/esptool), which is GPL 2 or later, so the exe as a whole is
passed on under those terms.
