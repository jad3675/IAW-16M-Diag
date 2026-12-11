#!/usr/bin/env python3
"""Draws box/docs/wiring.svg, the daughter box's wiring diagram. Run from the repo root."""

W, H = 1100, 700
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
text(30, 30, "16M daughter box: wiring for the first milestone (ECU to phone, no wideband)", 17, weight="bold")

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
line([(180, 540), (215, 540)], GREY)
out.append(f'<circle cx="220" cy="540" r="5" fill="#fff" stroke="{GREY}" stroke-width="2"/>')
text(232, 537, "spare pad, not connected:", 12, colour=GREY)
text(232, 553, "see hardware.md", 12, colour=GREY)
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
box(840, 50, 230, 600, "#eef6ee")
text(955, 630, "ESP32-DevKitC-32E", anchor="middle", weight="bold")
for y, name in ((90, "5V"), (150, "GND"), (220, "3V3"), (490, "GPIO16  (UART2 RX)"), (530, "GPIO17  (UART2 TX)"), (590, "GPIO27")):
    text(850, y + 5, name, weight="bold")
text(850, 290, "Kept free for later:", 12, colour=GREY)
text(850, 308, "GPIO21, 22  wideband ADC (I2C)", 12, colour=GREY)
text(850, 326, "GPIO25, 26  serial out to the AiM", 12, colour=GREY)
text(850, 362, "On the board already:", 12, colour=GREY)
text(850, 380, "BOOT button (GPIO0), USB", 12, colour=GREY)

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

text(30, 660, "Numbers beside U1 are the L9637D's own pin numbers (SO-8, on an adapter board). Every ground symbol is one net on the board.", 12, colour=GREY)
text(30, 678, "Red: supply. Blue: signal. Pin positions on the 3-pin plug are not shown because sources disagree: identify K, L and ground as hardware.md describes.", 12, colour=GREY)

svg = (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {W} {H}" width="{W}" height="{H}" '
       f'font-family="Helvetica, Arial, sans-serif">\n' + "\n".join(out) + "\n</svg>\n")
open("box/docs/wiring.svg", "w", encoding="utf-8").write(svg)
print("wrote box/docs/wiring.svg")
