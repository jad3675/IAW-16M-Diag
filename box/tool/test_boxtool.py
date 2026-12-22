"""python -m unittest, from this folder. A pretend box answers the commands; no serial port needed."""
import time
import unittest

from boxtool import report
from boxtool.checks import FAIL, PASS, SKIP, Bench, Operator
from boxtool.firmware import NotFirmware, version_of
from boxtool.link import Link, LinkError, fields


class Pretend:
    """Stands in for the serial port. [answers] maps a command to the text the box sends back."""
    def __init__(self, answers):
        self.answers, self.out, self.asked = answers, b"", []
    in_waiting = 1

    def write(self, data):
        command = data.decode().strip()
        self.asked.append(command)
        # the box's own log runs through everything, sometimes on the same line
        self.out += b"[   12s] handshake\n[   13s] star" + b"\n" + self.answers.get(command, "@error unknown").encode() + b"\n"

    def read(self, n):
        data, self.out = self.out[:7], self.out[7:]      # cut anywhere
        if not data:
            time.sleep(0.005)
        return data

    def close(self): pass


GOOD = {"@info": "@info version=0.5 slot=app0 trial=0 setup=0 mac=A1B2C3D4E5F6 flash=4194304 rev=301 reset=1 heap=9 state=1 name=My 916",
        "@bench on": "@bench on", "@bench off": "@bench off", "@adc": "@adc found=1 mv1=3300 mv2=-3300",
        "@echo": "@echo done=1 a=12/12/0 b=192/192/0", "@low": "@line hears=0", "@high": "@line hears=1",
        "@radio": "@radio wifi=1 seen=4 best=-50 bluetooth=1 name=My 916"}


def link(answers):
    l = Link.__new__(Link)
    l.log, l.cancelled, l.serial, l.partial = (lambda s: None), (lambda: False), Pretend(answers), b""
    return l


def outcomes(answers, **kw):
    return {r.title: r.outcome for r in Bench(link(answers), Operator(), **kw).run(guided=False)}


class Tests(unittest.TestCase):
    def test_good_board(self):
        self.assertEqual(set(outcomes(GOOD, expected="0.5").values()), {PASS})

    def test_each_fault_is_caught(self):
        for command, answer, title in (
                ("@adc", "@adc found=0 mv1=0 mv2=0", "Wideband ADC"),
                ("@echo", "@echo done=1 a=12/12/0 b=191/192/1", "K driver, echo"),
                ("@echo", "@echo done=1 a=0/0/0 b=0/0/0", "K driver, echo"),
                ("@low", "@line hears=1", "K driver, levels"),
                ("@radio", "@radio wifi=1 seen=0 best=-127 bluetooth=1 name=x", "Wifi and Bluetooth"),
                ("@radio", "@radio wifi=1 seen=3 best=-60 bluetooth=0 name=x", "Wifi and Bluetooth"),
                ("@info", GOOD["@info"].replace("4194304", "2097152"), "Box answers")):
            got = outcomes({**GOOD, command: answer})
            self.assertEqual([t for t, o in got.items() if o == FAIL], [title], answer)

    def test_old_firmware(self):
        self.assertEqual(outcomes(GOOD, expected="0.6")["Box answers"], FAIL)

    def test_stops_with_an_ecu_there(self):
        l = link({**GOOD, "@bench on": "@bench refused an ECU is answering"})
        results = Bench(l, Operator()).run()
        self.assertEqual(results[-1].outcome, FAIL)
        self.assertIn("ECU", results[-1].detail)
        self.assertNotIn("@low", l.serial.asked)

    def test_lines_are_let_go_and_bench_mode_left(self):
        l = link(GOOD)
        Bench(l, Operator()).run(guided=False)
        self.assertGreater(l.serial.asked.index("@high"), l.serial.asked.index("@low"))
        self.assertEqual(l.serial.asked[-1], "@bench off")

    def test_words(self):
        self.assertEqual(fields("wifi=1 name=My 916")["name"], "My 916")
        self.assertEqual(version_of(b"\xE9" + b"16M-BOX-FIRMWARE:\0" + b"x" * 9 + b"16M-BOX-FIRMWARE:0.5;"), "0.5")
        for bad in (b"\xE9 no marker", b"<html>16M-BOX-FIRMWARE:0.5;"):
            self.assertRaises(NotFirmware, version_of, bad)
        with self.assertRaises(LinkError):
            link({}).ask("@adc")
        bench = Bench(link(GOOD), Operator())
        self.assertIn("all passed", report.text(bench.run(guided=False), bench.info, "1.0"))


if __name__ == "__main__":
    unittest.main()
