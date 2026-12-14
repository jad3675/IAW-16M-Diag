"""Writes bom.csv from design.py: one line per distinct part, with its LCSC number."""
import csv, sys
from design import PARTS, LCSC

HERE = sys.path[0]
groups = {}
for ref, (lib, val, fp, pins, note) in PARTS.items():
    groups.setdefault((val, fp), []).append(ref)
with open(f"{HERE}/bom.csv", "w", newline="") as f:
    w = csv.writer(f)
    w.writerow(["Qty", "Refs", "Value", "Footprint", "LCSC", "Part"])
    for (val, fp), refs in groups.items():
        lcsc, part = LCSC.get((val, fp), ("", "bare copper, no part"))
        w.writerow([len(refs), " ".join(refs), val, fp.split(":")[1], lcsc, part])
print(len(groups), "lines")
