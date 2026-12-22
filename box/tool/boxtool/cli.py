"""The command line. With no arguments, the window."""
import argparse
import sys
import time
from pathlib import Path

from . import __version__, report
from .checks import FAIL, Bench, Operator, wait_for_start
from .firmware import Firmware, NotFirmware
from .link import Cancelled, Link, LinkError, pick, ports


class Terminal(Operator):
    def ask(self, title, text):
        print("\n" + text)
        while True:
            a = input("  y = yes, n = no, s = skip: ").strip().lower()
            if a[:1] in ("y", "n", "s"):
                return {"y": True, "n": False, "s": None}[a[0]]

    def watch(self, title, text, look, yes_no=False, every=0.3):
        if yes_no:
            # The box has to be kept at it while the person looks, so the question runs beside it.
            import threading
            answer = []
            asker = threading.Thread(target=lambda: answer.append(self.ask(title, text)), daemon=True)
            asker.start()
            while not answer:
                look()
                asker.join(every)
            return answer[0]
        print("\n" + text + "\n  (Ctrl-C to skip)")
        try:
            while True:
                done, words = look()
                print("\r  %-24s" % words, end="", flush=True)
                if done:
                    print()
                    return True
                time.sleep(every)
        except KeyboardInterrupt:
            print()
            return None


def do_ports(args):
    for device, what in ports():
        print(device, what)
    return 0


def do_flash(args):
    from .flash import flash
    firmware = Firmware(args.file)
    port = pick(args.port)
    last = [-1]

    def progress(f):
        if int(f * 100) != last[0]:
            last[0] = int(f * 100)
            print("\r  %3d%%" % last[0], end="" if f < 1 else "\n", flush=True)
    flash(port, firmware, log=(print if args.verbose else lambda s: None), progress=progress, erase=args.erase, baud=args.baud)
    print("Written and verified. Tap RESET to start it.")
    with Link(port, log=print if args.verbose else lambda s: None) as link:
        if not wait_for_start(link):
            raise LinkError("The box has not started. Tap RESET, then run the test.")
    print("The box is running.")
    return 0


def do_test(args):
    expected = None
    try:
        expected = Firmware().version
    except NotFirmware:
        pass
    with Link(pick(args.port), log=print if args.verbose else lambda s: None) as link:
        bench = Bench(link, Terminal(), expected)
        results = bench.run(guided=not args.auto, finished=lambda r: print("%-24s %-8s %s" % (r.title, r.outcome, r.detail)))
    print("\nResult: " + report.verdict(results))
    if args.report:
        path = Path(args.report)
        path = path / report.file_name(bench.info) if path.is_dir() else path
        path.write_text(report.text(results, bench.info, __version__), encoding="utf-8")
        print("Saved " + str(path))
    return 1 if any(r.outcome == FAIL for r in results) else 0


def do_log(args):
    with Link(pick(args.port), log=print) as link:
        try:
            while True:
                for _ in link.lines(3600):
                    pass
        except KeyboardInterrupt:
            return 0


def parser():
    p = argparse.ArgumentParser(prog="16M-Box-Tool", description="Flashes and bench-tests the 16M daughter box. With no arguments, opens a window.")
    p.add_argument("--version", action="version", version=__version__)
    sub = p.add_subparsers(dest="command")
    sub.add_parser("ports", help="list serial ports").set_defaults(run=do_ports)
    f = sub.add_parser("flash", help="write the firmware through J5")
    f.add_argument("--file", help="another firmware.bin instead of the one packed in")
    f.add_argument("--erase", action="store_true", help="wipe the board first: code, name, paired phones, calibration")
    f.add_argument("--baud", type=int, default=460800)
    f.set_defaults(run=do_flash)
    t = sub.add_parser("test", help="bench test, no bike connected")
    t.add_argument("--auto", action="store_true", help="only the steps that need nobody")
    t.add_argument("--report", help="save the results to this file or folder")
    t.set_defaults(run=do_test)
    l = sub.add_parser("log", help="show what the box is saying")
    l.set_defaults(run=do_log)
    for s in (f, t, l):
        s.add_argument("--port", help="COM5, for instance; not needed with one adapter plugged in")
        s.add_argument("--verbose", action="store_true")
    return p


def main(argv=None):
    args = parser().parse_args(argv)
    if not args.command:
        from .gui import main as window
        return window()
    try:
        return args.run(args)
    except (LinkError, NotFirmware, OSError) as e:
        print("\n" + str(e), file=sys.stderr)
        return 2
    except (Cancelled, KeyboardInterrupt):
        print("\nStopped.")
        return 3
