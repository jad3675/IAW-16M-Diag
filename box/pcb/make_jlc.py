"""Writes the JLCPCB order files: Gerbers + drill zip, parts list (BOM) and placement (CPL).
Every part with an LCSC number in design.LCSC is assembled, through-hole included.
Test points and solder jumpers are bare copper and have no part. Needs kicad-cli."""
import csv, os, shutil, subprocess, sys, zipfile
from design import PARTS, LCSC

HERE = sys.path[0]
FAB = f"{HERE}/fab"
PCB = f"{HERE}/box.kicad_pcb"
# JLC's part models don't share KiCad's zero angle. Checked in JLC's placement preview
# (desktop app, rev B): the module, the SOIC and VSSOP chips and the pin headers.
# Anything else: check the preview. JLC's rotation is counterclockwise seen from the top.
ROT_FIX = {"ESP32-WROOM-32E": 270,
           "PinHeader_1x06_P2.54mm_Vertical": 270, "PinHeader_1x04_P2.54mm_Vertical": 270, "SOIC-8_3.9x4.9mm_P1.27mm": 270, "SOIC-16_3.9x9.9mm_P1.27mm": 270,
           "VSSOP-10_3x3mm_P0.5mm": 270}


LCSC_NAME = {"C474892": "Screw terminal 2P 3.5mm", "C318884": "Tact switch"}


def run(*args):
    subprocess.run(["kicad-cli", *args], check=True, capture_output=True)


def gerbers():
    tmp = "/tmp/box-gerbers"
    shutil.rmtree(tmp, ignore_errors=True); os.makedirs(tmp)
    run("pcb", "export", "gerbers", "-l", "F.Cu,B.Cu,F.Mask,B.Mask,F.SilkS,B.SilkS,F.Paste,Edge.Cuts",
        "--subtract-soldermask", "-o", tmp + "/", PCB)
    run("pcb", "export", "drill", "--format", "excellon", "--excellon-separate-th", "-u", "mm", "-o", tmp + "/", PCB)
    with zipfile.ZipFile(f"{FAB}/16M-box-B-gerbers.zip", "w", zipfile.ZIP_DEFLATED) as z:
        for f in sorted(os.listdir(tmp)):
            z.write(f"{tmp}/{f}", f)


def bom_cpl():
    run("pcb", "export", "pos", "--format", "csv", "--units", "mm", "--side", "front", "-o", "/tmp/box-pos.csv", PCB)
    pos = {r["Ref"]: r for r in csv.DictReader(open("/tmp/box-pos.csv"))}
    groups, missing = {}, []
    with open(f"{FAB}/jlc-cpl.csv", "w", newline="") as f:
        w = csv.writer(f)
        w.writerow(["Designator", "Mid X", "Mid Y", "Layer", "Rotation"])
        for ref, (lib, val, fp, pins, note) in PARTS.items():
            part = LCSC.get((val, fp))
            if not part:
                if not (ref.startswith("TP") or ref.startswith("JP")):
                    missing.append(ref)
                continue
            r = pos[ref]
            pkg = fp.split(":")[1]
            w.writerow([ref, r["PosX"] + "mm", r["PosY"] + "mm", "Top",
                        (float(r["Rot"]) + ROT_FIX.get(pkg, 0)) % 360])
            groups.setdefault((pkg, part[0]), []).append((ref, val))
    with open(f"{FAB}/jlc-bom.csv", "w", newline="") as f:
        w = csv.writer(f)
        w.writerow(["Comment", "Designator", "Footprint", "LCSC Part #"])
        for (pkg, lcsc), items in groups.items():
            vals = sorted({v for _, v in items})
            w.writerow([LCSC_NAME.get(lcsc, " / ".join(vals)), ",".join(r for r, _ in items), pkg, lcsc])
    if missing:
        sys.exit(f"no LCSC part for {missing}")
    return sum(len(v) for v in groups.values()), len(groups)


if __name__ == "__main__":
    os.makedirs(FAB, exist_ok=True)
    gerbers()
    print("%d parts, %d lines" % bom_cpl())
