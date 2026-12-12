#!/usr/bin/env python3
"""Draws box/docs/wiring.svg, the daughter box's wiring diagram. Run from the repo root."""

W, H = 1100, 1060
out = []
INK, RED, BLUE, GREY = "#1b1b1b", "#b3261e", "#1f5fa8", "#6b6b6b"


def line(pts, colour=INK, width=2):
    d = " ".join(f"{x},{y}" for x, y in pts)
    out.append(f'<polyline points="{d}" fill="none" stroke="{colour}" stroke-width="{width}" stroke-linejoin="round"/>')


def dot(x, y, colour=INK):
    out.append(f'<circle cx="{x}" cy="{y}" r="4" fill="{colour}"/>')


def text(x, y, s, size=13, anchor="start", colour=INK, weight="normal"):
    out.append(f'<text x="{x}" y="{y}" font-size="{size}" text-anchor="{anchor}" fill="{colour}" font-weight="{weight}">{s}</text>')


def box(x, y, w, h, fill="#f4f1ea"):
    out.append(f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="6" fill="{fill}" stroke="{INK}" stroke-width="2"/>')


def ground(x, y):
    line([(x, y), (x, y + 10)])
    for i, half in enumerate((12, 8, 4)):
        line([(x - half, y + 10 + 5 * i), (x + half, y + 10 + 5 * i)])


def resistor_v(x, y1, y2, label, value):
    mid = (y1 + y2) // 2
    line([(x, y1), (x, mid - 22)], RED)
    out.append(f'<rect x="{x - 7}" y="{mid - 22}" width="14" height="44" fill="#fff" stroke="{INK}" stroke-width="2"/>')
    line([(x, mid + 22), (x, y2)], BLUE)
    text(x - 14, mid - 2, label, anchor="end", weight="bold")
    text(x - 14, mid + 14, value, 12, anchor="end")


def cap_v(x, y, label, value, colour=RED, side="right"):
    """A capacitor hanging from (x, y) to a ground symbol."""
    line([(x, y), (x, y + 34)], colour)
    line([(x - 11, y + 34), (x + 11, y + 34)])
    line([(x - 11, y + 41), (x + 11, y + 41)])
    line([(x, y + 41), (x, y + 62)])
    ground(x, y + 62)
    tx, anchor = (x + 16, "start") if side == "right" else (x - 16, "end")
    text(tx, y + 34, label, anchor=anchor, weight="bold")
    for i, v in enumerate(value.split("|")):
        text(tx, y + 50 + 15 * i, v, 12, anchor=anchor)


def diode_h(x, y, label, value, colour=RED):
    out.append(f'<polygon points="{x},{y - 10} {x},{y + 10} {x + 18},{y}" fill="{INK}"/>')
    line([(x + 18, y - 10), (x + 18, y + 10)], INK, 3)
    text(x + 9, y - 30, label, anchor="middle", weight="bold")
    text(x + 9, y - 16, value, 12, anchor="middle")


out.append(f'<rect width="{W}" height="{H}" fill="#ffffff"/>')
text(30, 30, "16M daughter box: wiring", 17, weight="bold")

# ---- supply, left to right along the top
text(30, 70, "Switched +12 V", weight="bold")
text(30, 112, "live with the key on", 12, colour=GREY)
out.append(f'<circle cx="150" cy="90" r="6" fill="#fff" stroke="{INK}" stroke-width="2"/>')
line([(156, 90), (175, 90)], RED)
out.append(f'<rect x="175" y="81" width="46" height="18" fill="#fff" stroke="{INK}" stroke-width="2"/>')
line([(175, 90), (221, 90)], INK, 1)
text(198, 70, "F1", anchor="middle", weight="bold")
text(198, 116, "2 A, at the tap", 12, anchor="middle")
line([(221, 90), (300, 90)], RED)
dot(256, 90, RED)

# TVS from the fused feed to ground
line([(256, 90), (256, 130)], RED)
out.append(f'<polygon points="246,152 266,152 256,134" fill="{INK}"/>')
line([(244, 132), (248, 134), (264, 134), (268, 136)], INK, 3)
line([(256, 152), (256, 176)])
ground(256, 176)
text(240, 140, "D2", anchor="end", weight="bold")
text(240, 156, "1.5KE24A", 12, anchor="end")

diode_h(300, 90, "D1", "1N5819")
line([(318, 90), (600, 90)], RED)
text(500, 80, "V12P", 12, anchor="middle", colour=RED, weight="bold")

for x in (345, 390, 440, 580):
    dot(x, 90, RED)
cap_v(440, 90, "C1", "470 µF|35 V")
cap_v(580, 90, "C2", "100 nF", side="left")

# buck regulator
box(600, 58, 130, 64)
text(665, 84, "U2  TSR 1-2450", anchor="middle", weight="bold")
text(665, 102, "12 V in, 5 V out", 12, anchor="middle")
text(606, 116, "1", 11, colour=GREY)
text(724, 116, "3", 11, anchor="end", colour=GREY)
text(672, 136, "2", 11, colour=GREY)
line([(665, 122), (665, 150)])
ground(665, 150)
line([(730, 90), (840, 90)], RED)
text(785, 80, "+5 V", 12, anchor="middle", colour=RED, weight="bold")

# ---- battery negative
text(30, 250, "Battery negative", weight="bold")
text(30, 268, "or a frame earth: the box's", 12, colour=GREY)
text(30, 284, "supply return", 12, colour=GREY)
out.append(f'<circle cx="150" cy="245" r="6" fill="#fff" stroke="{INK}" stroke-width="2"/>')
line([(156, 245), (200, 245), (200, 262)])
ground(200, 262)

# ---- diagnostic plug
box(30, 420, 150, 200, "#eef3f8")
text(105, 444, "Bike's 3-pin", anchor="middle", weight="bold")
text(105, 460, "diagnostic plug", anchor="middle", weight="bold")
text(170, 495, "K", anchor="end", weight="bold")
text(170, 545, "L", anchor="end", weight="bold")
text(170, 595, "ground", anchor="end", weight="bold")
line([(180, 490), (470, 490)], BLUE, 3)
text(250, 480, "K-line", 12, colour=BLUE, weight="bold")
# L driver: a second L9637D, shown as a list because its wires would cross everything else
line([(180, 540), (250, 540)], BLUE, 3)
box(250, 516, 176, 128)
text(338, 510, "U5  L9637D, L driver", anchor="middle", weight="bold")
for i, row in enumerate(("pin 6 K: the plug's L wire", "pin 7 VS: V12P", "pin 3 VCC: +3.3 V", "pin 4 TX: GPIO17, as U1",
                         "pin 5: ground.  1, 2, 8 open", "R3 510 Ω: pin 6 to V12P")):
    text(260, 538 + 18 * i, row, 12)
line([(180, 590), (215, 590), (215, 606)])
ground(215, 606)

# K pull-up and the driver's supply
resistor_v(345, 90, 490, "R1", "510 Ω, ½ W")
dot(345, 490, BLUE)
line([(390, 90), (390, 450), (470, 450)], RED)
dot(390, 300, RED)
line([(390, 300), (420, 300)], RED)
cap_v(420, 300, "C3", "100 nF")

# ---- line driver
box(470, 420, 150, 180)
text(545, 410, "U1  L9637D", anchor="middle", weight="bold")
for y, name, pin in ((450, "VS", 7), (490, "K", 6), (530, "LI  (open)", 8), (570, "GND", 5)):
    text(478, y + 5, name, weight="bold")
    text(464, y - 6, str(pin), 11, anchor="end", colour=GREY)
for y, name, pin in ((450, "VCC", 3), (490, "RX", 1), (530, "TX", 4), (570, "(open)  LO", 2)):
    text(612, y + 5, name, anchor="end", weight="bold")
    text(626, y - 6, str(pin), 11, colour=GREY)
line([(470, 570), (448, 570), (448, 620)])
ground(448, 620)

# ---- ESP32 board
box(840, 50, 230, 940, "#eef6ee")
text(955, 972, "ESP32-DevKitC-32E", anchor="middle", weight="bold")
for y, name in ((90, "5V"), (150, "GND"), (220, "3V3"), (490, "GPIO16  (UART2 RX)"), (530, "GPIO17  (UART2 TX)"), (590, "GPIO27"),
                (750, "GPIO21  (I2C SDA)"), (790, "GPIO22  (I2C SCL)"), (910, "GPIO25  (UART1 TX)")):
    text(850, y + 5, name, weight="bold")
text(850, 300, "On the board already:", 12, colour=GREY)
text(850, 318, "BOOT button (GPIO0), USB", 12, colour=GREY)

line([(840, 150), (800, 150), (800, 166)])
ground(800, 166)
# 3.3 V to the driver
line([(620, 450), (740, 450), (740, 220), (840, 220)], RED)
text(790, 210, "+3.3 V", 12, anchor="middle", colour=RED, weight="bold")
dot(740, 330, RED)
line([(740, 330), (700, 330)], RED)
cap_v(700, 330, "C4", "100 nF", side="left")
# data
line([(620, 490), (840, 490)], BLUE)
line([(620, 530), (840, 530)], BLUE)
text(790, 482, "to the ESP32", 11, anchor="middle", colour=BLUE)
text(790, 546, "from the ESP32", 11, anchor="middle", colour=BLUE)
# status LED
line([(840, 590), (812, 590)])
out.append(f'<rect x="768" y="583" width="44" height="14" fill="#fff" stroke="{INK}" stroke-width="2"/>')
text(790, 574, "R2  1 k", 12, anchor="middle", weight="bold")
line([(768, 590), (738, 590)])
out.append(f'<polygon points="738,580 738,600 720,590" fill="{INK}"/>')
line([(720, 580), (720, 600)], INK, 3)
text(729, 574, "LED", 12, anchor="middle", weight="bold")
line([(720, 590), (690, 590), (690, 610)])
ground(690, 610)

# ---- wideband inputs: matched dividers into a differential ADC
out.append(f'<line x1="30" y1="662" x2="820" y2="662" stroke="{GREY}" stroke-width="1" stroke-dasharray="4 4"/>')
text(30, 682, "Wideband (optional): each controller's 0 to 5 V output, logged and never sent to the ECU", 13, weight="bold")


def flag(x, y, label):
    """A supply net label: a short stub up to a bar."""
    line([(x, y), (x, y - 16)], RED)
    line([(x - 10, y - 16), (x + 10, y - 16)], RED, 3)
    text(x, y - 22, label, 12, anchor="middle", colour=RED, weight="bold")


for y, name in ((720, "Wideband 1 +"), (760, "Wideband 1 −"), (800, "Wideband 2 +"), (840, "Wideband 2 −")):
    text(30, y + 5, name, weight="bold")
    out.append(f'<circle cx="150" cy="{y}" r="6" fill="#fff" stroke="{INK}" stroke-width="2"/>')
    line([(156, y), (250, y)], BLUE)
    out.append(f'<rect x="250" y="{y - 13}" width="46" height="26" rx="3" fill="#fff" stroke="{INK}" stroke-width="2"/>')
    text(273, y + 5, "÷2", anchor="middle", weight="bold")
    line([(296, y), (470, y)], BLUE)
for y, label in ((720, "C5"), (800, "C6")):
    dot(390, y, BLUE); dot(390, y + 40, BLUE)
    line([(390, y), (390, y + 17)], BLUE)
    line([(379, y + 17), (401, y + 17)]); line([(379, y + 23), (401, y + 23)])
    line([(390, y + 23), (390, y + 40)], BLUE)
    text(408, y + 18, label, weight="bold"); text(408, y + 33, "100 nF", 12)
text(30, 778, "JP1 links it to ground", 11, colour=GREY)
text(30, 858, "JP2 links it to ground", 11, colour=GREY)

box(470, 698, 150, 164)
text(545, 878, "U3  ADS1115 breakout", anchor="middle", weight="bold")
for y, name in ((720, "A0"), (760, "A1"), (800, "A2"), (840, "A3")):
    text(478, y + 5, name, weight="bold")
for y, name in ((720, "VDD"), (750, "SDA"), (790, "SCL"), (840, "GND, ADDR")):
    text(612, y + 5, name, anchor="end", weight="bold")
line([(620, 720), (680, 720)], RED)
flag(680, 720, "+3.3 V")
line([(620, 750), (840, 750)], BLUE)
line([(620, 790), (840, 790)], BLUE)
line([(620, 840), (680, 840), (680, 852)])
ground(680, 852)

# one divider, drawn out
box(30, 900, 248, 92, "#fafafa")
text(42, 918, "Each ÷2 block", 12, weight="bold")
line([(60, 945), (95, 945)], BLUE)
out.append(f'<rect x="95" y="938" width="44" height="14" fill="#fff" stroke="{INK}" stroke-width="2"/>')
line([(139, 945), (230, 945)], BLUE)
dot(170, 945, BLUE)
line([(170, 945), (170, 952)], BLUE)
out.append(f'<rect x="163" y="952" width="14" height="24" fill="#fff" stroke="{INK}" stroke-width="2"/>')
line([(170, 976), (170, 978)])
line([(158, 980), (182, 980)]); line([(162, 984), (178, 984)]); line([(166, 988), (174, 988)])
text(117, 932, "10 k", 11, anchor="middle"); text(184, 968, "10 k", 11)
text(52, 962, "in", 11, colour=GREY); text(236, 949, "to ADC", 11, colour=GREY)
text(205, 918, "0.1 % parts", 11, colour=GREY)

# ---- AiM output
box(560, 890, 150, 76)
text(635, 984, "U4  MAX3232 breakout", anchor="middle", weight="bold")
text(702, 915, "T1IN", anchor="end", weight="bold"); text(568, 915, "T1OUT", weight="bold")
text(568, 950, "GND", weight="bold"); text(702, 950, "VCC", anchor="end", weight="bold")
line([(710, 910), (840, 910)], BLUE)
line([(710, 945), (760, 945)], RED)
flag(760, 945, "+3.3 V")
line([(560, 910), (446, 910)], BLUE)
out.append(f'<circle cx="440" cy="910" r="6" fill="#fff" stroke="{INK}" stroke-width="2"/>')
text(428, 906, "To the AiM logger's", anchor="end", weight="bold"); text(428, 922, "RS-232 receive wire", anchor="end", weight="bold")
line([(560, 945), (446, 945)])
out.append(f'<circle cx="440" cy="945" r="6" fill="#fff" stroke="{INK}" stroke-width="2"/>')
dot(500, 945)
line([(500, 945), (500, 957)])
ground(500, 957)
text(428, 950, "and its ground", 12, anchor="end", colour=GREY)

text(30, 1020, "Numbers beside U1 are the L9637D's own pin numbers (SO-8, on an adapter board). Every ground symbol is one net on the board; +3.3 V is the DevKitC's 3V3 pin.", 12, colour=GREY)
text(30, 1038, "Red: supply. Blue: signal. 3-pin plug, as measured on one Fiat adapter lead: 1 = L, 2 = ground, 3 = K. See hardware.md before trusting it on another lead.", 12, colour=GREY)

svg = (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {W} {H}" width="{W}" height="{H}" '
       f'font-family="Helvetica, Arial, sans-serif">\n' + "\n".join(out) + "\n</svg>\n")
open("box/docs/wiring.svg", "w", encoding="utf-8").write(svg)
print("wrote box/docs/wiring.svg")
