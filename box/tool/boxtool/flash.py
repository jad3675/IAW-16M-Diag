"""Writes the firmware to a board through its programming header, with Espressif's esptool."""
import contextlib
import time

import esptool
from esptool import cmds
from esptool.logger import TemplateLogger, log as esptool_log
from serial import SerialException, serial_for_url

from .link import Cancelled, LinkError, explain

HOLD = "On the board: hold BOOT (SW2, by the 6-pin header), tap RESET (SW1), let go of BOOT."


class _Quiet(TemplateLogger):
    """Turns esptool's console output into our log lines and one progress figure."""

    def __init__(self, log, progress, cancelled):
        self.log, self.progress, self.cancelled = log, progress, cancelled
        self.done = 0      # parts finished, as a share of everything
        self.part = 0.0    # the current part's share

    def print(self, *args, **kwargs):
        text = " ".join(str(a) for a in args).strip()
        if text and set(text) - set("._ ") and not text.startswith("Connecting"):
            self.log(text)

    def note(self, message):
        if not message.startswith("Pre-connection"):       # said on every try
            self.log(message)

    def warning(self, message): self.log("Warning: " + message)
    def error(self, message): self.log("Error: " + message)
    def stage(self, finish=False): pass
    def set_verbosity(self, verbosity): pass

    def progress_bar(self, cur_iter, total_iters, prefix="", suffix="", bar_length=30):
        if self.cancelled():
            raise Cancelled()
        self.progress(min(1.0, self.done + self.part * cur_iter / max(1, total_iters)))


def _find(port, say, cancelled, seconds):
    """Waits for the chip's own loader to answer, which it does once the buttons have been worked."""
    # One open port for the whole wait: Windows will not let the next try have it while the last still does.
    line = serial_for_url(port, 115200, do_not_open=True)
    line.dtr = line.rts = False
    line.open()
    say(HOLD)
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        if cancelled():
            line.close()
            raise Cancelled()
        with contextlib.suppress(esptool.FatalError):       # nobody there yet
            return cmds.detect_chip(line, 115200, "no-reset", False, 1)
    line.close()
    raise LinkError("The board never went into download mode. Check the 12 V, that the adapter's TX goes to J5 "
                    "pin 3 and RX to pin 2, and the order of the buttons.")


def flash(port, firmware, log=print, say=print, progress=lambda f: None, cancelled=lambda: False,
          erase=False, baud=460800, wait=120):
    """Returns {"chip", "mac", "flash"}. The board is left waiting for a tap of RESET."""
    # esptool keeps one logger object and takes only the class from what it is given, so the values follow separately
    settings = vars(_Quiet(log, progress, cancelled))
    quiet = esptool_log
    quiet.set_logger(_Quiet(log, progress, cancelled))
    vars(quiet).update(settings)
    esp = None
    try:
        esp = _find(port, say, cancelled, wait)
        if esp.CHIP_NAME != "ESP32":
            raise LinkError("That is an %s, not this board's ESP32." % esp.CHIP_NAME)
        found = {"chip": esp.get_chip_description(), "mac": "".join("%02X" % b for b in esp.read_mac())}
        say("Board found: %s. Writing version %s." % (found["chip"], firmware.version))
        esp = cmds.run_stub(esp)
        try:
            esp.change_baud(baud)
        except Exception:
            raise LinkError("The adapter cannot do %d baud. Try again at a lower speed." % baud)
        cmds.attach_flash(esp)
        found["flash"] = cmds.detect_flash_size(esp)
        if found["flash"] != "4MB":
            raise LinkError("The board's flash reads as %s, where it should be 4MB." % found["flash"])
        if erase:
            say("Erasing everything first: code, name, paired phones and calibration.")
            cmds.erase_flash(esp)
        for address, data in firmware.parts:
            quiet.part = len(data) / firmware.size
            # compares the flash's own checksum with the file's when it is done, and raises if they differ
            cmds.write_flash(esp, [(address, data)], flash_size="keep")
            quiet.done += quiet.part
        progress(1.0)
        return found
    except (SerialException, OSError) as e:
        raise LinkError(explain(e)) from e
    except esptool.FatalError as e:
        raise LinkError("Writing failed: %s" % e) from e
    finally:
        with contextlib.suppress(Exception):
            esp._port.close()
