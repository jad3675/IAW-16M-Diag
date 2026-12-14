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
PLACE = {
    "U6": (12.75, 25.0, 90),
    "J5": (8.5, 5.0, 90), "SW2": (13.0, 8.5, 0), "R13": (24.0, 10.5, 90),
    "C9": (8.0, 38.5, 90), "C10": (10.6, 38.5, 90), "R12": (14.0, 37.0, 0), "C11": (14.0, 39.6, 0),
    "SW1": (17.5, 41.0, 0), "D3": (8.0, 44.5, 0), "R2": (13.5, 44.5, 90),
    "U3": (33.0, 4.5, 90), "U4": (54.86, 45.5, 270),
    # divider rows run A3 at the top to A0 at the bottom, so the four runs from
    # the ADS1115 header (A0 leftmost) fan out without crossing
    "R10": (58, 4, 0), "R11": (64, 4, 0), "R8": (58, 8, 0), "R9": (64, 8, 0),
    "R6": (58, 12, 0), "R7": (64, 12, 0), "R4": (58, 16, 0), "R5": (64, 16, 0),
    "C6": (70, 4, 0), "C5": (70, 12, 0), "JP2": (76.5, 4, 0), "JP1": (76.5, 12, 0),
    "U1": (62, 26, 0), "C3": (67.5, 24, 0), "C4": (67.5, 28, 0), "R1": (59, 32.5, 0),
    "U5": (62, 38.5, 0), "C7": (67.5, 36.5, 0), "C8": (67.5, 40.5, 0), "R3": (59, 44.5, 0),
    "D2": (75, 45.5, 90), "D1": (79.8, 45.5, 90), "C1": (84.0, 45.5, 0),
    "U2": (80, 24, 0), "C2": (73.5, 21, 90), "C12": (90.5, 24, 90),
    "J3": (96, 20.4, 90), "J2": (96, 34, 90), "J1": (96, 45, 90), "J4": (91.5, 16, 90),
}
CLASSES = {  # name: (track, clearance, via dia, via drill)
    "Default": (0.25, 0.2, 0.6, 0.3),
    "Power": (0.6, 0.25, 0.8, 0.4),
    "Ground": (0.6, 0.25, 0.8, 0.4),  # left to the pours, not the router
    "Line": (0.4, 0.3, 0.8, 0.4),   # K and L carry battery voltage
}
NET_CLASS = {n: "Power" for n in POWER_NETS - {"GND"}} | {"GND": "Ground"} | {"KLINE": "Line", "LLINE": "Line", "AIM_232": "Line"}


def spread(x, y, rot):
    """Stretches the layout along the box: room for the router between sections."""
    if x >= 89: x += 10
    elif x >= 55: x += 5
    return x, y, rot


PLACE = {r: spread(*p) for r, p in PLACE.items()}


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
        if ref == "C1":   # lies flat: the upright-can outline would only mislead
            for g in fp.GraphicalItems():
                if g.GetLayer() == pcbnew.F_SilkS:
                    g.SetLayer(pcbnew.F_Fab)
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
    # C1 lies flat: its body covers this area
    for a, b in (((86.75, 29.5), (94.75, 29.5)), ((94.75, 29.5), (94.75, 43.5)), ((94.75, 43.5), (86.75, 43.5)), ((86.75, 43.5), (86.75, 29.5))):
        segment(board, pcbnew.F_SilkS, a, b, 0.15)
    text(board, pcbnew.F_SilkS, "C1 body", 90.75, 36.5, 1.0)
    text(board, pcbnew.F_SilkS, "+", 87.2, 45.5, 1.4)   # C1 pad 1

    text(board, pcbnew.F_SilkS, "16M box A", 41.5, 22.0, 1.5)
    text(board, pcbnew.F_SilkS, "antenna end", 4.0, 25, 0.8)
    text(board, pcbnew.B_SilkS, "github.com/jad3675/IAW-16M-Diag", 55, 25, 1.2).SetMirrored(True)
    for i, line in enumerate(("Wires, pad 1 square:", "J1  +12V  GND", "J2  L  GND  K",
                              "J3  WB1  R1  WB2  R2", "J4  AiM-RS232  GND")):
        text(board, pcbnew.F_SilkS, line, 41.5, 30 + i * 1.8, 1.0)
    board.Save(path)
    return board

if __name__ == "__main__":
    build(f"{HERE}/box.kicad_pcb")
    print("saved")
