"""Writes bom.csv from design.py, one line per distinct part."""
import csv, sys
from collections import OrderedDict
from design import PARTS

HERE = sys.path[0]
PART_NO = {  # manufacturer part numbers where the value alone isn't enough
    "ESP32-WROOM-32E": "Espressif ESP32-WROOM-32E-N4",
    "TSR 1-2433": "Traco TSR 1-2433",
    "L9637D": "ST E-L9637D013TR",
    "1.5KE24A": "Littelfuse 1.5KE24A (unidirectional, not CA)",
    "1N5819": "Vishay 1N5819",
    "ADS1115 board": "ADS1115 breakout, Adafruit 1085 pin order (check yours)",
    "MAX3232 board": "SparkFun BOB-11189",
}
groups = OrderedDict()
for ref, (lib, val, fp, pins, note) in PARTS.items():
    key = (val, fp.split(":")[1])
    groups.setdefault(key, []).append(ref)
with open(f"{HERE}/bom.csv", "w", newline="") as f:
    w = csv.writer(f)
    w.writerow(["Qty", "Refs", "Value", "Footprint", "Part"])
    for (val, fp), refs in groups.items():
        w.writerow([len(refs), " ".join(refs), val, fp, PART_NO.get(val, "")])
print(len(groups), "lines")
