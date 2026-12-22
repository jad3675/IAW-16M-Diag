"""Packs the tool and the firmware into one Windows exe: python build.py  (on Windows, after "pio run").

Needs: pip install -r requirements.txt pyinstaller
"""
import os
import shutil
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
BUILT = HERE.parent / "firmware" / ".pio" / "build" / "box"


def gather():
    target = HERE / "firmware"
    target.mkdir(exist_ok=True)
    for name in ("bootloader.bin", "partitions.bin", "firmware.bin"):
        shutil.copy(BUILT / name, target / name)
    home = Path(os.environ.get("PLATFORMIO_CORE_DIR", Path.home() / ".platformio"))
    shutil.copy(home / "packages/framework-arduinoespressif32/tools/partitions/boot_app0.bin", target)


def pack():
    import PyInstaller.__main__ as pyinstaller
    pyinstaller.run([
        str(HERE / "boxtool" / "__main__.py"), "--name", "16M-Box-Tool", "--onefile", "--noconfirm", "--clean",
        # A console program, so commands work in a terminal; its console is hidden when Explorer started it.
        "--console", "--hide-console", "hide-early",
        "--paths", str(HERE), "--add-data", str(HERE / "firmware") + os.pathsep + "firmware",
        "--collect-data", "esptool", "--collect-submodules", "esptool.targets", "--collect-submodules", "serial",
        "--distpath", str(HERE / "dist"), "--workpath", str(HERE / "build"), "--specpath", str(HERE / "build"),
    ])


if __name__ == "__main__":
    if "--no-gather" not in sys.argv:
        gather()
    pack()
