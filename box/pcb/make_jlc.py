"""Writes JLCPCB assembly files for the surface-mount parts only.
Through-hole parts are left for hand soldering. Needs kicad-cli on the path."""
import csv, subprocess, sys
HERE = sys.path[0]
LCSC = {  # value, footprint -> LCSC part
    ("ESP32-WROOM-32E", "ESP32-WROOM-32E"): "C701341",
    ("L9637D", "SOIC-8_3.9x4.9mm_P1.27mm"): "C153038",
    ("10k", "R_0805_2012Metric"): "C17414",
    ("1k", "R_0805_2012Metric"): "C17513",
    ("100nF", "C_0805_2012Metric"): "C49678",
    ("1uF", "C_0805_2012Metric"): "C28323",
    ("10uF", "C_1206_3216Metric"): "C13585",
}
subprocess.run(["kicad-cli", "pcb", "export", "pos", "--format", "csv", "--units", "mm", "--side", "front",
                "--smd-only", "-o", "/tmp/box-pos.csv", f"{HERE}/box.kicad_pcb"], check=True, capture_output=True)
rows = list(csv.DictReader(open("/tmp/box-pos.csv")))
with open(f"{HERE}/fab/jlc-cpl.csv", "w", newline="") as f:
    w = csv.writer(f)
    w.writerow(["Designator", "Mid X", "Mid Y", "Layer", "Rotation"])
    for r in rows:
        w.writerow([r["Ref"], r["PosX"] + "mm", r["PosY"] + "mm", "Top", r["Rot"]])
groups = {}
for r in rows:
    groups.setdefault((r["Val"], r["Package"]), []).append(r["Ref"])
with open(f"{HERE}/fab/jlc-bom.csv", "w", newline="") as f:
    w = csv.writer(f)
    w.writerow(["Comment", "Designator", "Footprint", "LCSC Part #"])
    for (val, pkg), refs in groups.items():
        w.writerow([val, ",".join(refs), pkg, LCSC.get((val, pkg), "")])
print(len(rows), "parts,", len(groups), "lines")
