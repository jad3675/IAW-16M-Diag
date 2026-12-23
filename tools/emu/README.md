# Running a chip image

A 68HC11 emulator with enough of the ECU around it to boot a chip image and hold a diagnostic
conversation with it: the serial port with real byte timing, the periodic interrupt, the A/D
converter and the EEPROM. It is how the app's claims about ECUs nobody here owns were checked.

No chip image is in this repository. Every script takes the path of one you supply.

    cd tools/emu
    python3 run.py <image>                  wake-up bytes, handshake, the reply to every request
    python3 run.py <image> --tests 84 86    also run those actuator tests and show which outputs moved
    python3 dis.py <image> 8000 8040        a listing of part of the program

Plain Python 3, nothing to install.

## What it runs

| Image | Shape | Seen to work |
| --- | --- | --- |
| 1.6M, Ducati | 32K, or 64K with the program in the top half | stock and tuned 916 chips |
| 1.6M, MV Agusta | 64K, program in the top half | an F4 750 and a Brutale 910 R chip |
| 1.5M | 64K, program from 4000h, boot block at FA00h | a stock 2000 Monster 900 i.e. chip |

`machine.py` works out which it has been given. RAM, the registers and the EEPROM are in the same
places on all three; what differs is where the chip sits in memory and where the main loop starts,
and the loop is found by running the program, not looked up.

## What it does not do

- There is no crank signal. On the 916 program engine speed can be put straight into RAM
  (`machine.rpm = 3000`), because its addresses are known; the MV and 1.5M programs run with the
  engine stopped, which is all the diagnostic line needs.
- Time inside an actuator test is not modelled, so how long a test runs means nothing. Coil and
  injector tests report failure because nothing is on the end of the wire to answer.
- On the two MV images the coil, injector and tach tests end at once with a failure and no output
  moves, though clear faults runs. Why is not known; a blank EEPROM is the first suspect. On the
  916 and 1.5M images every test runs.
- The outputs go nowhere. `run.py --tests` reports which register and latch bits changed.
- The EEPROM starts blank.

## Files

- `hc11.py`     instruction decoder
- `emu.py`      the CPU
- `ecu.py`      the ECU around it: converter, timer, EEPROM, the main loop a frame at a time, and
                the 916 program's RAM addresses
- `sci.py`      the serial port and the diagnostic line, in real time; a tester's handshake and requests
- `machine.py`  an ECU from any of the images above
- `run.py`      the command line
- `dis.py`      plain listing
- `asm.py`      a small assembler, enough for patches
