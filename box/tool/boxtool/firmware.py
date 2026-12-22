"""Finds the four files a blank board needs, and reads the version out of the firmware."""
import re
import sys
from pathlib import Path

LAYOUT = {"bootloader.bin": 0x1000, "partitions.bin": 0x8000, "boot_app0.bin": 0xE000, "firmware.bin": 0x10000}
MARKER = re.compile(rb"16M-BOX-FIRMWARE:(\d+\.\d+);")


class NotFirmware(Exception):
    pass


def bundle_dir():
    """The files packed into the exe, or beside the source once build.py has put them there."""
    return Path(getattr(sys, "_MEIPASS", Path(__file__).resolve().parent.parent)) / "firmware"


def version_of(data):
    found = MARKER.search(data)
    if not data.startswith(b"\xE9") or not found:
        raise NotFirmware("That is not firmware for this box.")
    return found.group(1).decode()


class Firmware:
    """Everything to write, as [(address, bytes)]. [app] replaces the packed firmware.bin."""

    def __init__(self, app=None):
        folder = bundle_dir()
        missing = [n for n in LAYOUT if not (folder / n).exists() and not (app and n == "firmware.bin")]
        if missing:
            raise NotFirmware("No firmware packed with this program (%s). Run build.py first." % ", ".join(missing))
        read = lambda n: Path(app).read_bytes() if app and n == "firmware.bin" else (folder / n).read_bytes()
        self.parts = [(address, read(name)) for name, address in LAYOUT.items()]
        self.version = version_of(self.parts[-1][1])
        self.size = sum(len(d) for _, d in self.parts)
