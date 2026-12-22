"""The serial line to a running box: its log, and the @ commands of its bench mode."""
import os
import re
import time

import serial
from serial.tools import list_ports


class LinkError(Exception):
    pass


class Cancelled(Exception):
    pass


def ports():
    """[(device, description)], USB adapters first."""
    found = sorted(list_ports.comports(), key=lambda p: (p.vid is None, p.device))
    # For trying the tool on an emulated board: BOXTOOL_PORT=socket://127.0.0.1:5561
    extra = os.environ.get("BOXTOOL_PORT")
    return ([(extra, "")] if extra else []) + [(p.device, p.description or "") for p in found]


def pick(port=None):
    if port:
        return port
    usb = [p.device for p in list_ports.comports() if p.vid is not None]
    if len(usb) == 1:
        return usb[0]
    raise LinkError("No USB-serial adapter found. Is it plugged in?" if not usb else
                    "More than one USB-serial port: %s. Say which." % ", ".join(usb))


def explain(error):
    text = str(error)
    if "PermissionError" in text or "Access is denied" in text:
        return "Another program has that port open. Close it (a serial monitor, perhaps) and try again."
    if "FileNotFoundError" in text or "could not open port" in text:
        return "That port is not there. Is the adapter plugged in?"
    return text or type(error).__name__


class Link:
    def __init__(self, port, log=lambda line: None, cancelled=lambda: False):
        self.log, self.cancelled = log, cancelled
        self.serial = serial.serial_for_url(port, 115200, timeout=0.1, do_not_open=True)
        # Some adapters have these wired to a board's reset. Leave the box alone.
        self.serial.dtr = self.serial.rts = False
        try:
            self.serial.open()
        except (serial.SerialException, OSError) as e:
            raise LinkError(explain(e)) from e
        self.partial = b""

    def close(self):
        self.serial.close()

    __enter__ = lambda self: self

    def __exit__(self, *_):
        self.close()

    def lines(self, seconds):
        """Lines as they arrive, until [seconds] have gone by. A quiet moment gives None, so callers can look around."""
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            if self.cancelled():
                raise Cancelled()
            try:
                data = self.serial.read(max(1, self.serial.in_waiting))
            except (serial.SerialException, OSError) as e:
                raise LinkError("The adapter has gone: " + explain(e)) from e
            self.partial += data
            while b"\n" in self.partial:
                raw, self.partial = self.partial.split(b"\n", 1)
                line = raw.decode("utf-8", "replace").strip("\r\x00 ")
                if line:
                    self.log(line)
                    yield line
            if not data:
                yield None

    def ask(self, command, seconds=3.0, tries=2):
        """Sends "@name ..." and returns the fields of the "@name" answer."""
        name = "@line" if command in ("@low", "@high") else command.split()[0]
        for _ in range(tries):
            # The leading newline ends anything half-typed that noise may have put in its buffer.
            try:
                self.serial.write(b"\n" + command.encode() + b"\n")
            except (serial.SerialException, OSError) as e:
                raise LinkError("The adapter has gone: " + explain(e)) from e
            for line in self.lines(seconds):
                if line is None:
                    continue
                at = line.find("@")
                if at < 0:
                    continue
                word, _, rest = line[at:].partition(" ")
                if word == name:
                    return fields(rest)
                if word == "@error":
                    raise LinkError("The box said: " + rest)
        raise LinkError("The box did not answer %s." % command)


def fields(text):
    """ "a=1 b=2 name=My 916" as a dict. name comes last and may hold spaces; "" keeps the whole text. """
    out = {"": text.strip()}
    m = re.search(r"(?:^| )name=(.*)$", text)
    if m:
        out["name"] = m.group(1).strip()
        text = text[:m.start()]
    for pair in text.split():
        key, eq, value = pair.partition("=")
        if eq:
            out[key] = value
    return out
