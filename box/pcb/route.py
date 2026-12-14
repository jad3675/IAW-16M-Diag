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


def via(net, x, y, dia=0.8, drill=0.4):
    v = pcbnew.PCB_VIA(b)
    v.SetPosition(pcbnew.VECTOR2I(mm(100 + x), mm(100 + y)))
    v.SetWidth(mm(dia)); v.SetDrill(mm(drill)); v.SetNet(net); v.SetLocked(True)
    b.Add(v)


# Hand-laid before the router runs: the module's 3V3 pin (2) is on the far side
# from everything else, and Freerouting never finds its way out. Go under the module.
v33 = b.FindNet("+3V3")
lay(v33, [(8.76, 33.4), (8.76, 31.0)], pcbnew.F_Cu, 0.6)
via(v33, 8.76, 31.0)
lay(v33, [(8.76, 31.0), (28.5, 31.0)], pcbnew.B_Cu, 0.6)   # the router picks it up from here
via(v33, 28.5, 31.0)
# ADS1115 (0.5 mm pitch): ground pins 1 and 3 bracketed outside the pads to a via,
# VDD (pin 8) out through a via to C13 by the bottom layer.
gnd0 = b.FindNet("GND")
lay(gnd0, [(37.8, 8.0), (36.7, 8.0), (36.7, 9.0), (37.8, 9.0)], pcbnew.F_Cu, 0.3)
lay(gnd0, [(36.7, 8.5), (35.6, 8.5)], pcbnew.F_Cu, 0.3)
via(gnd0, 35.6, 8.5, 0.6, 0.3)
lay(v33, [(42.2, 9.0), (43.7, 9.0)], pcbnew.F_Cu, 0.3)
via(v33, 43.7, 9.0, 0.6, 0.3)
lay(v33, [(43.7, 9.0), (43.7, 12.6)], pcbnew.B_Cu, 0.3)
via(v33, 43.7, 12.6, 0.6, 0.3)
lay(v33, [(43.7, 12.6), (40.95, 12.6)], pcbnew.F_Cu, 0.3)
lay(gnd0, [(39.05, 12.6), (39.05, 14.4)], pcbnew.F_Cu, 0.3)
via(gnd0, 39.05, 14.4, 0.6, 0.3)
# 12 V to the two pull-ups, down the bottom layer from the bulk capacitor
v12 = b.FindNet("V12P")
for y_pad, y_via in ((20.0, 22.5), (30.0, 32.5)):
    lay(v12, [(82.04, y_pad), (82.04, y_via)], pcbnew.F_Cu, 0.5)
    via(v12, 82.04, y_via)
lay(v12, [(82.04, 22.5), (82.04, 34.0), (75.3, 34.0)], pcbnew.B_Cu, 0.5)
via(v12, 75.3, 34.0)
lay(v12, [(75.3, 34.0), (75.3, 39.3)], pcbnew.F_Cu, 0.5)
# and from the reverse-polarity diode to the bulk capacitor and the regulator
lay(v12, [(86.6, 45.7), (75.3, 45.7), (75.3, 39.3)], pcbnew.F_Cu, 0.5)
via(v12, 74.0, 45.7)
lay(v12, [(75.3, 45.7), (74.0, 45.7)], pcbnew.F_Cu, 0.5)
lay(v12, [(74.0, 45.7), (72.7, 47.0), (61.3, 47.0), (60.0, 45.7), (60.0, 45.0)], pcbnew.B_Cu, 0.5)
pcbnew.ExportSpecctraDSN(b, "/tmp/box.dsn")
subprocess.run(["xvfb-run", "-a", "java", "-jar", FR, "-de", "/tmp/box.dsn", "-do", "/tmp/box.ses", "-mp", "100"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, cwd="/tmp")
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
