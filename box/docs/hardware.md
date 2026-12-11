# Daughter box: hardware for the first milestone

ECU to phone over Bluetooth. No wideband, no wifi page, no AiM output yet; their pins are kept free.

**Not built.** Part choices and pin numbers below were checked against data sheets on 2026-12-11.
Nothing has been powered.

![Wiring diagram](wiring.svg)

## Parts

| Ref | Part | Qty | Why this one |
|---|---|---|---|
| | **ESP32-DevKitC-32E** (Espressif, ESP32-WROOM-32E module, 4 MB) | 1 | Bluetooth LE and wifi, three UARTs, GPIO16/17 free on this module. Any 38-pin WROOM-32 board with the same pin names will do. Socket it on two 19-way header strips. |
| U1 | **E-L9637D** (ST, SO-8) | 1, and a spare | ISO 9141 K-line driver. Supply 4.5 to 36 V on VS, logic supply 3 to 7 V on VCC, so it runs straight from the ESP32's 3.3 V with no level shifting. Its TX input has its own pull-up, so the line stays released while the ESP32 boots. `E-L9637D013TR` is the same chip on a reel. |
| | SOIC-8 to DIP-8 adapter board | 1 | The L9637D is surface mount only. Generic. |
| U2 | **TSR 1-2450** (Traco, SIP-3) | 1 | 5 V 1 A switching regulator in a 7805's footprint. 6.5 to 36 V in, -40 to +85 °C. No heat sink, no external parts needed below 32 V. |
| D1 | **1N5819** | 1 | Series Schottky, 40 V 1 A. Stops C1 discharging back into the bike while cranking. |
| D2 | **1.5KE24A** (unidirectional, DO-201) | 1 | Transient suppressor. Stands off 20.5 V, so 14.6 V of lithium charging is nowhere near it; clamps at 33.2 V, under U1's and U2's 36 V. |
| R1 | 510 Ω, ½ W or more | 1 | The tester's K-line pull-up to battery voltage, as ISO 9141 has it. It dissipates 0.4 W if the line is ever stuck low at 14.4 V. |
| R2 | 1 kΩ | 1 | LED current. |
| | LED, any colour | 1 | Status, visible without a phone. |
| C1 | 470 µF 35 V electrolytic, 105 °C | 1 | Rides through short dips. |
| C2, C3, C4 | 100 nF ceramic | 3 | Decoupling, close to U2's input, U1 pin 7 and U1 pin 3. |
| F1 | Inline blade fuse holder with a **2 A** fuse | 1 | At the point the feed is tapped, not at the box. |
| | Fiat 3-pin to OBD adapter lead, a second one | 1 | Cut off the OBD end and keep the 3-pin plug with its tails: it is known to fit the bike and its wires are already identified by the lead you have. The alternative is a 3-way AMP Superseal 1.5 housing and terminals. |
| | Perfboard, 22 AWG wire, heat-shrink, a box | | |

Not needed yet: an I2C ADC breakout for the wideband, and an RS-232 driver for the AiM.

Sources: [L9637](https://www.st.com/en/automotive-analog-and-power/l9637.html),
[TSR 1](https://tracopower.com/tsr1-datasheet),
[1.5KE24A](https://www.littelfuse.com/products/overvoltage-protection/tvs-diodes/leaded/1-5ke/1-5ke24a),
[ESP32-DevKitC](https://docs.espressif.com/projects/esp-dev-kits/en/latest/esp32/esp32-devkitc/user_guide.html).
The 1N5819 is from memory, not looked up.

## Connections

| From | To |
|---|---|
| Switched +12 V | F1, then D2's cathode and D1's anode |
| D2 anode | Ground |
| D1 cathode (**V12P**) | C1 +, C2, U2 pin 1, R1, U1 pin 7 (VS), C3 |
| U2 pin 2 | Ground |
| U2 pin 3 (+5 V) | DevKitC `5V` |
| DevKitC `3V3` | U1 pin 3 (VCC), C4 |
| DevKitC `GPIO17` | U1 pin 4 (TX) |
| DevKitC `GPIO16` | U1 pin 1 (RX) |
| U1 pin 6 (K) | R1's other end, and the plug's K wire |
| U1 pin 5 | Ground |
| U1 pins 2 (LO) and 8 (LI) | Nothing. The data sheet defines the outputs for an open LI. |
| DevKitC `GPIO27` | R2, LED anode; LED cathode to ground |
| DevKitC `GND` | Ground |
| Plug's ground wire | Ground |
| Battery negative or a frame earth | Ground |

Reserved, leave unconnected: `GPIO21`/`GPIO22` (I2C, wideband ADC) and `GPIO25`/`GPIO26` (serial to the AiM).

## The 3-pin plug

Published pin-outs for the Fiat 3-pin connector disagree with each other about which position is
K, L and ground, so none is repeated here. Two ways to be sure, and the first is enough:

1. **Copy the adapter you already use.** On the Fiat adapter lead, buzz each 3-pin position
   through to the OBD socket: the one that reaches OBD pin 7 is K, pin 15 is L, pins 4 and 5 are
   ground. Wire the box to match.
2. Cross-check on the bike with the key on and nothing plugged in: ground reads 0 Ω to battery
   negative, and K sits high.

### The L wire

The Fiat paperwork for the 16F has the tester talking on L and the ECU answering on K. The app
works on your bike through a KKL cable, but that does not settle whether K alone is enough,
because some KKL cables drive L as well and some leave it unconnected. The box as drawn drives K
only.

To find out before building: power the KKL cable from 12 V with nothing on its 3-pin end, and
meter OBD pin 15 of the cable against ground.

- **No voltage there:** the cable never drove L, your sessions were K alone, and the L pad stays empty.
- **About battery voltage:** the cable has an L driver. K alone is then unproven. Build it as
  drawn and try; if the ECU ignores the handshake (the LED keeps blinking slowly and the USB log
  never reaches "polling"), link the L pad to K. L is an input at the ECU under ISO 9141, so the
  link only lets the ECU hear on L what is on K. That fallback is untested.

## Supply

- **Feed.** Any circuit that is live with the key on and can spare 0.2 A. Best is one that comes
  up with the ECU, so the box is awake for the announcement. Not the battery direct.
- **Order matters:** fuse, then D2 to ground, then D1. D2 ahead of D1 clamps spikes of both signs.
  Connect the feed backwards and D2 conducts and takes the fuse out; nothing else is harmed.
- **Return.** Take the box's ground to battery negative or a frame earth with its own wire. Do not
  rely on the plug's ground pin to carry the supply current: what that pin joins inside the loom
  on a 916 has not been checked. Connecting both, as drawn, is what the Fiat adapter does with its
  black clip.
- **USB while on the bike.** The official DevKitC has a diode between its USB socket and the 5 V
  pin, so both can be connected at once. Many clones do not. With a clone, pull F1 before plugging
  into a computer.
- **Cranking.** U2 regulates down to 6.5 V in. Below that its output sags with the input, and how
  far the ESP32 hangs on has not been measured. If the box resets, it looks for the ECU again by
  itself, starting with one that is still in diagnostic mode.

## Build order

1. Supply only: F1, D2, D1, C1, C2, U2. Feed it 12 V and check 5 V at U2 pin 3 before anything
   else is connected. Reverse the feed once on purpose and watch the fuse go.
2. Add the DevKitC. Flash it over USB. The log prints the Bluetooth name and pairing passkey:
   write the passkey on the box. It will also report `LINE FAULT`, which is correct at this step,
   since there is no line driver yet.
3. Add U1 on its adapter, R1, C3, C4. With 12 V on and nothing on K, pin 6 should sit near V12P.
   The log should now alternate between "handshake" and "listening for the ECU", and the LED
   blink slowly. `LINE FAULT` and a fast blink now mean the box cannot hear its own bytes: U1's
   supply, R1, or TX and RX swapped.
4. On the bike, with the USB log running, key on.

## What the first run on the bike should answer

| Question | Where to look |
|---|---|
| Does the box boot in time to catch the announcement? | The log line `announcement 55 B0 80 80 80 85`. If it is absent the box still connects; it only means the box woke late. |
| Does it keep step with the ECU? | The `timing:` line every thousand requests. Mean should be 4096 µs, one tick. About 8200 means every request is missing a tick. |
| Is K alone enough? | It reaches `polling`. |
| Does it survive cranking? | `ECU found n time(s)` going up means the ECU dropped and was found again; the uptime in brackets going back to zero means the box itself reset. |
| Does Bluetooth hold from where the box sits, engine running? | `frames dropped` in the timing line, and the app. |
