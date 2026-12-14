"""Autoroutes box.kicad_pcb with Freerouting, then pours GND on both layers."""
import math, subprocess, sys
import pcbnew
from pcbnew import FromMM as mm
HERE = sys.path[0]
FR = sys.argv[1] if len(sys.argv) > 1 else "/home/claude/dl/fr/fr.jar"
pcb = f"{HERE}/box.kicad_pcb"
b = pcbnew.LoadBoard(pcb)


def lay(net, pts, layer, width):
    for (x1, y1), (x2, y2) in zip(pts, pts[1:]):
        t = pcbnew.PCB_TRACK(b)
        t.SetStart(pcbnew.VECTOR2I(mm(100 + x1), mm(100 + y1)))
        t.SetEnd(pcbnew.VECTOR2I(mm(100 + x2), mm(100 + y2)))
        t.SetLayer(layer); t.SetWidth(mm(width)); t.SetNet(net); t.SetLocked(True)
        b.Add(t)


def via(net, x, y):
    v = pcbnew.PCB_VIA(b)
    v.SetPosition(pcbnew.VECTOR2I(mm(100 + x), mm(100 + y)))
    v.SetWidth(mm(0.8)); v.SetDrill(mm(0.4)); v.SetNet(net); v.SetLocked(True)
    b.Add(v)


# Hand-laid before the router runs: the module's 3V3 pin (2) is on the far side
# from everything else, and Freerouting never finds its way out. Go under the module.
v33 = b.FindNet("+3V3")
lay(v33, [(8.76, 33.4), (8.76, 31.0)], pcbnew.F_Cu, 0.6)
via(v33, 8.76, 31.0)
lay(v33, [(8.76, 31.0), (28.5, 31.0)], pcbnew.B_Cu, 0.6)   # the router picks it up from here
# L9637D ground pins (5) each get a via of their own, so the pours always reach them
gnd0 = b.FindNet("GND")
for x, y in ((67.0, 26.0), (67.0, 38.5)):   # U1, U5 centres; pin 5 is at (+2.475, +1.905)
    lay(gnd0, [(x + 2.475, y + 1.905), (x + 3.9, y + 1.905)], pcbnew.F_Cu, 0.5)
    via(gnd0, x + 3.9, y + 1.905)
# ADS1115 inputs to their dividers: the router keeps losing these along the crowded top edge.
for net, pin_x, gap_y, row_y in (("A3", 55.86, 6.0, 4.0), ("A2", 53.32, 10.0, 8.0),
                                 ("A1", 50.78, 14.0, 12.0), ("A0", 48.24, 18.0, 16.0)):
    lay(b.FindNet(net), [(pin_x, 4.5), (pin_x, gap_y), (65.54, gap_y), (65.54, row_y)], pcbnew.B_Cu, 0.25)
pcbnew.ExportSpecctraDSN(b, "/tmp/box.dsn")
subprocess.run(["xvfb-run", "-a", "java", "-jar", FR, "-de", "/tmp/box.dsn", "-do", "/tmp/box.ses", "-mp", "100", "-inc", "Ground"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, cwd="/tmp")
pcbnew.ImportSpecctraSES(b, "/tmp/box.ses")


def stitch(b, gnd, pitch=4.0, keep=0.35):
    """GND vias on a grid wherever both layers are pour, to tie the two pours together."""
    zones = {z.GetLayer(): z for z in b.Zones() if not z.GetIsRuleArea() and z.GetNetname() == "GND"}
    placed = 0
    y = 4.0
    while y <= 46.0:
        x = 8.0          # clear of the antenna end
        while x <= 108.0:
            p = pcbnew.VECTOR2I(mm(100 + x), mm(100 + y))
            # the via (0.4 mm radius) plus a margin must sit wholly inside the pour on both layers
            ring = [p] + [pcbnew.VECTOR2I(p.x + int(mm(0.4 + keep) * math.cos(a)), p.y + int(mm(0.4 + keep) * math.sin(a)))
                          for a in (i * math.pi / 6 for i in range(12))]
            ok = all(zones[l].GetFilledPolysList(l).Contains(q) for l in (pcbnew.F_Cu, pcbnew.B_Cu) for q in ring)
            if ok:
                for f in b.GetFootprints():
                    if f.GetCourtyard(pcbnew.F_CrtYd).Collide(p, mm(0.5)):
                        ok = False; break
            if ok:
                v = pcbnew.PCB_VIA(b); v.SetPosition(p); v.SetWidth(mm(0.8)); v.SetDrill(mm(0.4)); v.SetNet(gnd)
                b.Add(v); placed += 1
            x += pitch
        y += pitch
    print("stitching vias", placed)


gnd = b.FindNet("GND")
for layer in (pcbnew.F_Cu, pcbnew.B_Cu):
    z = pcbnew.ZONE(b)
    z.SetLayer(layer); z.SetNet(gnd)
    z.SetLocalClearance(mm(0.25)); z.SetMinThickness(mm(0.25))
    z.SetPadConnection(pcbnew.ZONE_CONNECTION_THERMAL)
    z.SetThermalReliefGap(mm(0.25)); z.SetThermalReliefSpokeWidth(mm(0.4))
    o = z.Outline(); o.NewOutline()
    for x, y in ((0, 0), (110, 0), (110, 50), (0, 50)):
        o.Append(pcbnew.VECTOR2I(mm(100 + x), mm(100 + y)))
    b.Add(z)
pcbnew.ZONE_FILLER(b).Fill(b.Zones())
stitch(b, gnd)
pcbnew.ZONE_FILLER(b).Fill(b.Zones())
b.Save(pcb)
print("routed", len(b.GetTracks()), "track items")
