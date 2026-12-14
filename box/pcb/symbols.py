"""Writes box.kicad_sym: the symbols KiCad's own library does not have."""

def sym(name, ref, footprint, left, right, value=None, width=12.7, ptype=None):
    ptype = ptype or {}
    rows = max(len(left), len(right))
    h = rows * 2.54 + 2.54
    top, bot = h / 2, -h / 2
    out = [f'  (symbol "{name}" (in_bom yes) (on_board yes)',
           f'    (property "Reference" "{ref}" (at 0 {top + 1.27:.2f} 0) (effects (font (size 1.27 1.27))))',
           f'    (property "Value" "{value or name}" (at 0 {bot - 1.27:.2f} 0) (effects (font (size 1.27 1.27))))',
           f'    (property "Footprint" "{footprint}" (at 0 0 0) (effects (font (size 1.27 1.27)) hide))',
           f'    (property "Datasheet" "" (at 0 0 0) (effects (font (size 1.27 1.27)) hide))',
           f'    (symbol "{name}_0_1" (rectangle (start {-width/2:.2f} {top:.2f}) (end {width/2:.2f} {bot:.2f})'
           f' (stroke (width 0.254) (type default)) (fill (type background))))',
           f'    (symbol "{name}_1_1"']
    for side, pins in (("L", left), ("R", right)):
        for i, (num, pname) in enumerate(pins):
            y = top - 2.54 - i * 2.54
            x, ang = (-width/2 - 2.54, 0) if side == "L" else (width/2 + 2.54, 180)
            t = ptype.get(num, "passive")
            out.append(f'      (pin {t} line (at {x:.2f} {y:.2f} {ang}) (length 2.54)'
                       f' (name "{pname}" (effects (font (size 1.27 1.27))))'
                       f' (number "{num}" (effects (font (size 1.27 1.27)))))')
    out.append('    )\n  )')
    return "\n".join(out)

SYMS = [
    sym("L9637D", "U", "Package_SO:SOIC-8_3.9x4.9mm_P1.27mm",
        [("4", "TX"), ("1", "RX"), ("8", "LI"), ("2", "LO")], [("7", "VS"), ("6", "K"), ("3", "VCC"), ("5", "GND")],
        ptype={"4": "input", "1": "output", "8": "input", "2": "output", "7": "power_in", "6": "bidirectional",
               "3": "power_in", "5": "power_in"}),
    sym("Prog_Header", "J", "Connector_PinHeader_2.54mm:PinHeader_1x06_P2.54mm_Vertical", [],
        [("1", "GND"), ("2", "TXD0"), ("3", "RXD0"), ("4", "EN"), ("5", "IO0"), ("6", "3V3")], width=10.16),
    sym("Panel_Header", "J", "Connector_PinHeader_2.54mm:PinHeader_1x04_P2.54mm_Vertical", [],
        [("1", "BUTTON"), ("2", "GND"), ("3", "LED"), ("4", "GND")], width=10.16),
]

def write(path):
    with open(path, "w") as f:
        f.write('(kicad_symbol_lib (version 20220914) (generator box_pcb)\n' + "\n".join(SYMS) + '\n)\n')

if __name__ == "__main__":
    write("box.kicad_sym")
