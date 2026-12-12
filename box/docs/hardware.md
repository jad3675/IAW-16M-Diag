# Daughter box: hardware

Everything above the dashed line in the diagram is the box itself: ECU to phone. Below it are two
optional additions, the wideband inputs and the AiM output. Build the top half first; the firmware
runs the same with the rest missing.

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

For the wideband inputs:

| Ref | Part | Qty | Why this one |
|---|---|---|---|
| U3 | **ADS1115** breakout board | 1 | 16-bit ADC with two differential inputs, on I2C. It takes 2.0 to 5.5 V, so it runs from the 3.3 V rail and needs no level shifting. Its inputs must stay within 0.3 V of its supply, which is why the 0 to 5 V signals are halved first. `ADDR` to ground gives address 48h. Most breakouts carry the I2C pull-ups; if yours does not, add 4.7 kΩ from SDA and from SCL to 3.3 V. |
| | 10 kΩ **0.1%** resistors | 8 | Four matched halving dividers. Matching matters more than the value. |
| C5, C6 | 100 nF ceramic | 2 | Across each input pair at the ADC. |
| JP1, JP2 | Two-pin header and jumper | 2 | Ties a controller's signal return to the box's ground. |

For the AiM output:

| Ref | Part | Qty | Why this one |
|---|---|---|---|
| U4 | **MAX3232** breakout board | 1 | Turns the ESP32's 3.3 V serial into RS-232 levels, which the AiM's ECU input expects. Powered from 3.3 V. From memory, not looked up. |

Sources: [L9637](https://www.st.com/en/automotive-analog-and-power/l9637.html),
[TSR 1](https://tracopower.com/tsr1-datasheet),
[1.5KE24A](https://www.littelfuse.com/products/overvoltage-protection/tvs-diodes/leaded/1-5ke/1-5ke24a),
[ESP32-DevKitC](https://docs.espressif.com/projects/esp-dev-kits/en/latest/esp32/esp32-devkitc/user_guide.html),
[ADS1115](https://www.ti.com/lit/gpn/ads1115),
[AiM's serial protocol](https://support.aimshop.com/downloads/ecu/aim/AiM_SequentialCAN+UART.pdf).
The 1N5819 and the MAX3232 are from memory, not looked up.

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

Wideband, if fitted:

| From | To |
|---|---|
| DevKitC `3V3` | U3 `VDD` |
| DevKitC `GPIO21` | U3 `SDA` |
| DevKitC `GPIO22` | U3 `SCL` |
| U3 `GND` and `ADDR` | Ground |
| Wideband 1 output | 10 kΩ to U3 `A0`; 10 kΩ from `A0` to ground |
| Wideband 1 signal return | 10 kΩ to U3 `A1`; 10 kΩ from `A1` to ground; JP1 from the return to ground |
| Wideband 2 output and return | The same again on `A2` and `A3`, with JP2 |
| C5, C6 | `A0` to `A1`, and `A2` to `A3` |

AiM, if fitted:

| From | To |
|---|---|
| DevKitC `3V3` | U4 `VCC` |
| DevKitC `GPIO25` | U4 `T1IN` (logic side) |
| U4 `T1OUT` (RS-232 side) | The logger's RS-232 receive wire |
| U4 `GND` | Ground, and the logger's ground |

Which wire of the AiM harness is its RS-232 receive is in AiM's own pin-out for your logger; it
has not been looked up here.

## The 3-pin plug

Measured on 2026-12-12 by buzzing the owner's Fiat adapter lead from its 3-pin plug through to
its OBD socket. The numbers are the ones on the 3-pin connector.

| 3-pin position | Reaches OBD pin | So it is |
|---|---|---|
| 1 | 15 | L |
| 2 | 4 | Ground |
| 3 | 7 | K |

The adapter's battery clips feed OBD pin 16. No position of the 3-pin plug carries power, so the
box needs its own switched feed, as drawn.

Published pin-outs for this connector disagree with each other, which is why this one was
measured. It is one adapter lead: if yours is a different make, buzz it the same way before
trusting the table. Wire colours were not recorded.

Checked on the bike the same day, key off and nothing plugged in: position 2 of the bike's plug
reads 0 Ω to battery negative, so the plug's ground is a real ground. Key on, position 3 reads
battery voltage against position 2: that is K, and the ECU pulls it up itself.

### The L wire

The Fiat paperwork for the 16F has the tester talking on L and the ECU answering on K. The app
works on your bike through a KKL cable, but that does not settle whether K alone is enough,
because some KKL cables drive L as well and some leave it unconnected. The box as drawn drives K
only.

The adapter lead does carry L through (position 1 to OBD pin 15), so the lead does not settle it;
the cable does. To find out before building: power the KKL cable from 12 V with nothing on its
3-pin end, and meter OBD pin 15 of the cable against ground.

Measured on 2026-12-12 at the adapter's free 3-pin plug, with the clips on the battery, the cable
in the adapter and its USB end in the phone: position 3 (K) reads 12 V and position 1 (L) reads
12 V. An earlier reading of millivolts on L was taken without USB power and does not count. So
the owner's cable holds L high, which means it has at least a pull-up on L and probably a driver.
**K alone is unproven on this bike.**

Quickest way to close it without building anything: look at the back of the bike's own 3-pin
connector. If there is no wire in position 1, the ECU cannot be listening on L and K alone is
proven.

- **No voltage there:** the cable never drove L, your sessions were K alone, and the L pad stays empty.
- **About battery voltage:** the cable has an L driver. K alone is then unproven. Build it as
  drawn and try; if the ECU ignores the handshake (the LED keeps blinking slowly and the USB log
  never reaches "polling"), link the L pad to K. L is an input at the ECU under ISO 9141, so the
  link only lets the ECU hear on L what is on K. That fallback is untested.

## The wideband inputs

Each controller's output and its return go to their own differential pair, both through the same
halving divider. The ADC then measures output minus return, so a difference between the
controller's ground and the box's cancels instead of reading as mixture. The firmware turns the
reading back into millivolts at the controller: a quarter of a millivolt a count.

- **AEM X-Series:** white is the output, brown is the return. AEM's manual says brown must also be
  tied to ground at the logger, so **fit the jumper**.
- **Innovate LC-1, LC-2:** the analogue output on one input's `+`, and a wire from the
  controller's ground to that input's `−`. Jumper fitted or not; with it off the box measures
  against the controller's own ground, which is the better reading.
- **Any other controller:** the same idea. In the app, enter two points from its manual.
- A controller powered while the box is not does no harm: the dividers limit what reaches the ADC.
- An unused input reads about 0 V. Leave it set to Off in the app.

Nothing on this half of the board connects to the ECU.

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
2. Add the DevKitC. Flash it over USB. The log says `NOT SET UP` and how to reach the setup page:
   join its wifi, choose the box's code, and write the code on the box. It will also report
   `LINE FAULT`, which is correct at this step, since there is no line driver yet.
3. Add U1 on its adapter, R1, C3, C4. With 12 V on and nothing on K, pin 6 should sit near V12P.
   The log should now alternate between "handshake" and "listening for the ECU", and the LED
   blink slowly. `LINE FAULT` and a fast blink now mean the box cannot hear its own bytes: U1's
   supply, R1, or TX and RX swapped.
4. On the bike, with the USB log running, key on.
5. Wideband and AiM afterwards, one at a time. The log says `Wideband ADC found` when U3 answers.

## What the first run on the bike should answer

| Question | Where to look |
|---|---|
| Does the box boot in time to catch the announcement? | The log line `announcement 55 B0 80 80 80 85`. If it is absent the box still connects; it only means the box woke late. |
| Does it keep step with the ECU? | The `timing:` line every thousand requests. Mean should be 4096 µs, one tick. About 8200 means every request is missing a tick. |
| Is K alone enough? | It reaches `polling`. |
| Does it survive cranking? | `ECU found n time(s)` going up means the ECU dropped and was found again; the uptime in brackets going back to zero means the box itself reset. |
| Does Bluetooth hold from where the box sits, engine running? | `frames dropped` in the timing line, and the app's log, which reports frames lost on the way. |
| Is the wideband reading right? | The app's Live tab shows volts beside lambda. Put a meter on the controller's output. |
