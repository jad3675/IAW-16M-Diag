"""The bench test, step by step. What a step needs a person for goes through an Operator, which the
window and the command line each provide."""
import time
from dataclasses import dataclass

from .link import LinkError

PASS, FAIL, SKIP = "pass", "FAIL", "skipped"


@dataclass
class Result:
    title: str
    outcome: str
    detail: str = ""


class Operator:
    """What a step may ask of whoever is at the bench."""

    def ask(self, title, text):
        """True for yes, False for no, None to skip."""
        raise NotImplementedError

    def watch(self, title, text, look, yes_no=False, every=0.3):
        """Shows [text] and keeps calling look(), which returns (done, words to show), until it is done
        or the person answers. True, or with [yes_no] their yes or no. None if skipped."""
        raise NotImplementedError


class Bench:
    def __init__(self, link, operator, expected=None):
        self.link, self.operator, self.expected, self.info = link, operator, expected, {}

    # ---- by itself

    def alive(self):
        i = self.info = self.link.ask("@info", tries=4)
        said = "version %s, MAC %s, %d MB flash" % (i["version"], i["mac"], int(i["flash"]) // 1048576)
        if int(i["flash"]) != 4194304:
            return FAIL, said + " (should be 4)"
        if self.expected and i["version"] != self.expected:
            return FAIL, said + ", but this program carries %s. Flash it first." % self.expected
        return PASS, said

    def adc(self):
        a = self.link.ask("@adc")
        return (PASS, "answers on I2C") if a["found"] == "1" else (FAIL, "no answer: U3, R15, R16")

    def echo(self):
        e = self.link.ask("@echo", seconds=9, tries=1)
        if e["done"] != "1":
            return FAIL, "the box did not finish"
        words, good = [], True
        for key, speed in (("a", 1200), ("b", 7812)):
            back, sent, wrong = map(int, e[key].split("/"))
            good = good and sent > 0 and back == sent and wrong == 0
            words.append("%d of %d back at %d baud" % (back, sent, speed) + (", %d wrong" % wrong if wrong else ""))
        return (PASS if good else FAIL), ", ".join(words) + ("" if good else ": U1, R1, C3, C4")

    def follows(self):
        try:
            low = self.link.ask("@low")["hears"]
            high = self.link.ask("@high")["hears"]
        finally:
            self.link.ask("@high")
        return (PASS, "low and high both heard") if (low, high) == ("0", "1") else (FAIL, "sent low, heard %s; sent high, heard %s" % (low, high))

    def radio(self):
        r = self.link.ask("@radio", seconds=12, tries=1)
        if r["wifi"] != "1":
            return FAIL, "the box's wifi is off. A short press of BOOT turns it on."
        seen = int(r["seen"])
        said = "network \"%s\" up, " % r["name"] + ("%d others heard, best %s dBm" % (seen, r["best"]) if seen > 0 else "no other network heard")
        if r["bluetooth"] != "1":
            return FAIL, said + "; Bluetooth is not advertising"
        # Hearing nobody may only mean there is nobody: it is for the person to judge.
        return (PASS if seen > 0 else FAIL), said + ", Bluetooth advertising"

    # ---- with a person

    def _yes(self, title, text, bad):
        answer = self.operator.ask(title, text)
        return (SKIP, "") if answer is None else (PASS, "") if answer else (FAIL, bad)

    def supplies(self):
        return self._yes("Supplies", "Meter on DC volts, black on TP7 (ground).\n\n"
                         "TP5 should read 3.2 to 3.4 V.\nTP6 should read a few tenths less than your supply.\n\nBoth right?",
                         "supply wrong: U2, D1, D2")

    def lines_high(self):
        self.link.ask("@high")
        return self._yes("K and L, resting", "Nothing on the K and L terminals. Black on TP7.\n\n"
                         "TP1 (K) and TP2 (L) should both read close to TP6, about 12 V.\n\nBoth right?",
                         "a line is not pulled up: R1 and JP3 for K, R3 and JP4 for L")

    def lines_low(self):
        def hold():
            self.link.ask("@low")
            return False, "holding K and L low"
        # Asked again every couple of seconds, because the box lets go by itself after twenty.
        answer = self.operator.watch("K and L, pulled down", "The box is holding both lines low now. Black on TP7.\n\n"
                                     "TP1 (K) and TP2 (L) should both read under 1.5 V.\n\n"
                                     "This is the only check of the L driver, U5: the box cannot hear L.", hold, yes_no=True)
        self.link.ask("@high")
        return (SKIP, "") if answer is None else (PASS, "") if answer else (FAIL, "a driver is not pulling down: U1 for K (TP1), U5 for L (TP2)")

    def led(self):
        def blink():
            self.link.ask("@led " + ("on" if int(time.monotonic() * 2) % 2 else "off"))
            return False, "blinking"
        answer = self.operator.watch("LED", "Is the LED D3 (bottom left corner) blinking, about once a second?", blink, yes_no=True, every=0.1)
        return (SKIP, "") if answer is None else (PASS, "") if answer else (FAIL, "D3 or R2")

    def button(self):
        start = int(self.link.ask("@button")["presses"])

        def look():
            b = self.link.ask("@button")
            return int(b["presses"]) != start, "down" if b["down"] == "1" else "up"
        answer = self.operator.watch("BOOT button", "Press BOOT (SW2, by the 6-pin header) once.", look)
        return (SKIP, "") if answer is None else (PASS, "press seen")

    def _wideband(self, channel, terminal, sign):
        want = 3300 * sign

        def look():
            mv = int(self.link.ask("@adc")["mv%d" % channel])
            seen.append(mv)
            return abs(mv - want) < 200, "reads %.2f V" % (mv / 1000)
        seen = []
        answer = self.operator.watch("Wideband %d, %s" % (channel, terminal),
                                     "Jumper from J5 pin 6 (3.3 V, the end furthest from the module's antenna) to the %s terminal, and nothing else "
                                     "on the wideband terminals.\n\nWaiting for about %+.1f V. The step finishes by itself." % (terminal, want / 1000), look)
        return (SKIP, "last read %.2f V" % (seen[-1] / 1000) if seen else "") if answer is None else (PASS, "read %.2f V" % (seen[-1] / 1000))

    def aim(self):
        return self._yes("AiM output", "Take the jumper off first.\n\nBlack on TP7, red on the AiM terminal of J4.\n\n"
                         "It should rest at a negative voltage, about -5 to -6 V.\n\nRight?", "no RS-232 level: U4 and C14 to C18")

    def radio_seen(self):
        return self._yes("Seen by a phone", "Look at the wifi list on your phone, standing a few feet away.\n\n"
                         "Is \"%s\" there?" % self.info.get("name", "16M Box"), "not seen by the phone")

    AUTO = [("Box answers", "alive"), ("Wideband ADC", "adc"), ("K driver, echo", "echo"), ("K driver, levels", "follows"),
            ("Wifi and Bluetooth", "radio")]

    def guided(self):
        wb = lambda ch, t, s: (lambda: self._wideband(ch, t, s))
        return [("Supplies", self.supplies), ("K and L resting high", self.lines_high), ("K and L pulled low", self.lines_low),
                ("LED", self.led), ("BOOT button", self.button),
                ("Wideband 1 signal", wb(1, "WB1", 1)), ("Wideband 1 return", wb(1, "WB1-", -1)),
                ("Wideband 2 signal", wb(2, "WB2", 1)), ("Wideband 2 return", wb(2, "WB2-", -1)),
                ("AiM output", self.aim), ("Wifi seen by a phone", self.radio_seen)]

    def run(self, guided=True, started=lambda title: None, finished=lambda result: None):
        """Every step, in order. A failure does not stop the rest, unless the box is not answering at all."""
        results = []

        def step(title, work):
            started(title)
            try:
                outcome, detail = work()
            except LinkError as e:
                outcome, detail = FAIL, str(e)
            results.append(Result(title, outcome, detail))
            finished(results[-1])
            return outcome

        title, name = self.AUTO[0]
        step(title, getattr(self, name))
        if not self.info:
            return results
        try:
            mode = self.link.ask("@bench on", seconds=11, tries=1)[""]
        except LinkError as e:
            mode = str(e)
        if mode != "on":
            why = "an ECU is answering. Take the bike off the K and L terminals." if "ECU" in mode else mode
            results.append(Result("Bench mode", FAIL, why))
            finished(results[-1])
            return results
        try:
            for title, name in self.AUTO[1:]:
                step(title, getattr(self, name))
            for title, work in self.guided() if guided else []:
                step(title, work)
        finally:
            try:
                self.link.ask("@bench off", seconds=8)
            except Exception:
                pass            # it ends by itself in two minutes
        return results


def wait_for_start(link, seconds=60):
    """After flashing: waits for the tap on RESET, seen as the box's first words."""
    for line in link.lines(seconds):
        if line and "16M daughter box, firmware" in line:
            end = time.monotonic() + 2.5          # let it bring the radios up
            for _ in link.lines(2.5):
                if time.monotonic() > end:
                    break
            return True
    return False
