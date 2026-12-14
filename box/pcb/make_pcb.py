"""Builds box.kicad_pcb from design.py: places footprints, assigns nets, draws the outline.
Routing is done afterwards by route.py (Freerouting), then copper pours are added."""
import json, sys
import pcbnew
from pcbnew import FromMM as mm
from design import PARTS, FP, POWER_NETS

HERE = sys.path[0]
W, L = 50.0, 110.0          # Hammond 1455C: board max 50 x 119 mm
OX, OY = 100.0, 100.0       # where the board sits on KiCad's page
EDGE = 2.5                  # the extrusion's slots grip the long edges: nothing within this

# ref: (x, y, rotation). x runs along the box, antenna end at x = 0, wire end at x = L.
TERM_X, TERM_Y0, TERM_PITCH = 105.0, 9.3, 7.1   # terminal blocks, wire entry facing the end panel
TERMS = ["J3", "J9", "J2", "J8", "J4", "J1"]      # top to bottom
PLACE = {
    "U6": (12.75, 25.0, 90),
    "J5": (8.5, 5.0, 90), "SW2": (12.5, 10.6, 0), "R13": (19.5, 11.0, 90),
    "C9": (8.0, 38.5, 90), "C10": (10.6, 38.5, 90), "R12": (14.0, 37.5, 0), "C11": (14.0, 40.0, 0),
    "SW1": (21.0, 41.5, 0), "D3": (8.8, 44.5, 0), "R2": (12.3, 44.5, 0), "R14": (15.6, 44.5, 90),
    "J6": (28.0, 45.5, 90),
    # ADC, with the dividers between it and the wideband terminals
    "U3": (40.0, 9.0, 0), "C13": (40.0, 12.6, 180), "R15": (31.5, 6.5, 90), "R16": (33.7, 6.5, 90),
    "R5": (53.0, 4.5, 180), "R4": (58.0, 4.5, 180), "R7": (53.0, 7.5, 180), "R6": (58.0, 7.5, 180),
    "R9": (53.0, 10.5, 180), "R8": (58.0, 10.5, 180), "R11": (53.0, 13.5, 180), "R10": (58.0, 13.5, 180),
    "C5": (48.0, 6.0, 90), "C6": (48.0, 12.0, 90), "JP1": (63.0, 7.5, 0), "JP2": (63.0, 13.5, 0),
    # RS-232
    "U4": (44.0, 40.0, 0), "C14": (36.5, 36.8, 90), "C15": (36.5, 40.4, 90), "C16": (34.0, 36.8, 90),
    "C17": (34.0, 41.0, 90), "C18": (50.0, 36.0, 90),
    # line drivers: L above, K below, each driver -> pull-up -> solder jumper -> terminal
    "U5": (72.0, 19.0, 0), "C8": (66.0, 20.0, 90), "C7": (78.0, 17.5, 90), "R3": (85.0, 20.0, 0), "JP4": (94.5, 20.0, 0),
    "U1": (72.0, 29.0, 0), "C4": (66.0, 30.0, 90), "C3": (78.0, 27.5, 90), "R1": (85.0, 30.0, 0), "JP3": (94.5, 30.0, 0),
    "TP1": (91.0, 33.0, 0), "TP2": (91.0, 17.0, 0), "TP3": (60.0, 22.5, 0), "TP4": (60.0, 27.0, 0),
    "TP5": (54.0, 34.0, 0), "TP6": (88.5, 36.5, 0), "TP7": (54.0, 29.0, 0),
    # power
    "D2": (95.5, 41.5, 90), "D1": (88.6, 45.7, 0), "C1": (79.0, 39.3, 0), "C2": (90.5, 40.0, 90),
    "U2": (60.0, 45.0, 0), "C12": (71.0, 44.0, 90),
}
for _k, _ref in enumerate(TERMS):
    PLACE[_ref] = (TERM_X, TERM_Y0 + _k * TERM_PITCH, 90)
# what each terminal pin is, for the silkscreen: (pin 2 above, pin 1 below)
TERM_LABELS = {"J3": ("WB1-", "WB1"), "J9": ("WB2-", "WB2"), "J2": ("GND", "L"), "J8": ("GND", "K"),
               "J4": ("GND", "AiM"), "J1": ("GND", "+12V")}
CLASSES = {  # name: (track, clearance, via dia, via drill)
    "Default": (0.25, 0.2, 0.6, 0.3),
    "Power": (0.5, 0.2, 0.8, 0.4),
    "Rail": (0.3, 0.2, 0.6, 0.3),    # 3.3 V and ground: thin enough to leave the 0.5 mm-pitch ADC
    "Line": (0.4, 0.3, 0.8, 0.4),   # K and L carry battery voltage
}
NET_CLASS = {"VIN": "Power", "V12P": "Power", "+3V3": "Rail", "GND": "Rail"} | {n: "Line" for n in ("KLINE", "LLINE", "K_DRV", "L_DRV", "AIM_232")}


def xy(x, y):
    return pcbnew.VECTOR2I(mm(OX + x), mm(OY + y))


def segment(board, layer, a, b, width=0.1):
    s = pcbnew.PCB_SHAPE(board)
    s.SetShape(pcbnew.SHAPE_T_SEGMENT)
    s.SetStart(xy(*a)); s.SetEnd(xy(*b))
    s.SetLayer(layer); s.SetWidth(mm(width))
    board.Add(s)


def text(board, layer, s, x, y, size=1.2):
    t = pcbnew.PCB_TEXT(board)
    t.SetText(s); t.SetPosition(xy(x, y)); t.SetLayer(layer)
    t.SetTextSize(pcbnew.VECTOR2I(mm(size), mm(size))); t.SetTextThickness(mm(size * 0.15))
    board.Add(t)
    return t


def rule_area(board, pts, name):
    z = pcbnew.ZONE(board)
    z.SetIsRuleArea(True); z.SetZoneName(name)
    z.SetDoNotAllowTracks(True); z.SetDoNotAllowVias(True); z.SetDoNotAllowCopperPour(True)
    z.SetDoNotAllowPads(False); z.SetDoNotAllowFootprints(False)
    ls = pcbnew.LSET(); ls.AddLayer(pcbnew.F_Cu); ls.AddLayer(pcbnew.B_Cu)
    z.SetLayerSet(ls)
    o = z.Outline(); o.NewOutline()
    for p in pts:
        o.Append(xy(*p))
    board.Add(z)


def build(path):
    uuids = json.load(open(f"{HERE}/.uuids.json"))
    board = pcbnew.CreateEmptyBoard()
    bds = board.GetDesignSettings()
    ns = bds.m_NetSettings
    for name, (tw, cl, vd, vdr) in CLASSES.items():
        nc = ns.GetDefaultNetclass() if name == "Default" else pcbnew.NETCLASS(name)
        nc.SetTrackWidth(mm(tw)); nc.SetClearance(mm(cl)); nc.SetViaDiameter(mm(vd)); nc.SetViaDrill(mm(vdr))
        if name != "Default":
            ns.SetNetclass(name, nc)
    for net, cls in NET_CLASS.items():
        ns.SetNetclassPatternAssignment(net, cls)
    bds.m_CopperEdgeClearance = mm(0.5)

    nets = {}
    def net(name):
        if name not in nets:
            n = pcbnew.NETINFO_ITEM(board, name)
            board.Add(n)
            nets[name] = n
        return nets[name]

    for ref, (lib, val, fpname, pins, note) in PARTS.items():
        lib_name, fp_name = fpname.split(":")
        fp = pcbnew.FootprintLoad(f"{FP}/{lib_name}.pretty", fp_name)
        fp.SetFPID(pcbnew.LIB_ID(lib_name, fp_name))
        fp.SetReference(ref); fp.SetValue(val)
        x, y, rot = PLACE[ref]
        fp.SetPosition(xy(x, y)); fp.SetOrientationDegrees(rot)
        fp.SetPath(pcbnew.KIID_PATH(f"/{uuids[ref]}"))
        board.Add(fp)
        ref_t = fp.Reference()
        ref_t.SetTextSize(pcbnew.VECTOR2I(mm(0.8), mm(0.8))); ref_t.SetTextThickness(mm(0.12))
        for pad in fp.Pads():
            if ref == "U6" and pad.GetDrillSize().x and pad.GetDrillSize().x < mm(0.3):
                pad.SetDrillSize(pcbnew.VECTOR2I(mm(0.3), mm(0.3)))   # OSH Park's smallest drill is 0.254 mm
            n = pins.get(pad.GetNumber())
            if n:
                pad.SetNet(net(n))

    # outline
    corners = [(0, 0), (L, 0), (L, W), (0, W)]
    for a, b in zip(corners, corners[1:] + corners[:1]):
        segment(board, pcbnew.Edge_Cuts, a, b, 0.1)
    # nothing in the strips the extrusion's slots grip
    rule_area(board, [(0, 0), (L, 0), (L, EDGE), (0, EDGE)], "slot")
    rule_area(board, [(0, W - EDGE), (L, W - EDGE), (L, W), (0, W)], "slot")
    text(board, pcbnew.F_SilkS, "16M box B", 40.0, 22.0, 1.5)
    text(board, pcbnew.F_SilkS, "antenna end", 4.0, 25, 0.8)
    text(board, pcbnew.B_SilkS, "github.com/jad3675/IAW-16M-Diag", 55, 25, 1.2).SetMirrored(True)
    for k, ref in enumerate(TERMS):
        y1 = TERM_Y0 + k * TERM_PITCH
        top, bottom = TERM_LABELS[ref]
        text(board, pcbnew.F_SilkS, top, 100.2, y1 - 3.5, 0.8)
        text(board, pcbnew.F_SilkS, bottom, 100.2, y1, 0.8)
    text(board, pcbnew.F_SilkS, "cut to free L", 94.5, 22.2, 0.8)
    text(board, pcbnew.F_SilkS, "cut to free K", 96.0, 32.4, 0.7)
    text(board, pcbnew.F_SilkS, "bridge if no return", 63.0, 16.0, 0.8)
    board.Save(path)
    return board

if __name__ == "__main__":
    build(f"{HERE}/box.kicad_pcb")
    print("saved")
