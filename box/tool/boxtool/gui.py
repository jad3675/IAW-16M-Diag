"""The window. The work runs in a thread; everything it wants shown goes through one queue."""
import queue
import threading
import time
import tkinter as tk
from tkinter import filedialog, messagebox, ttk

from . import __version__, report
from .checks import FAIL, PASS, Bench, Operator, wait_for_start
from .firmware import Firmware, NotFirmware
from .link import Cancelled, Link, LinkError, ports

WIRING = ("1. Power: 12 V into J1. +12V is the last terminal, GND is next to it. No bike.\n"
          "2. Adapter set to 3.3 V, its VCC left off. To J5: GND to pin 1, adapter RX to pin 2, adapter TX to pin 3. "
          "Pin 1 is at the antenna end.\n"
          "3. Pick the port, then Flash, then Test.")


class Window(Operator):
    def __init__(self, root):
        self.root, self.jobs = root, queue.Queue()
        self.stop, self.answers, self.busy = threading.Event(), queue.Queue(), False
        self.results, self.info, self.app_file = [], {}, None
        root.title("16M Box Tool " + __version__)
        root.minsize(720, 640)
        self._build()
        self._say("Ready", "Flash writes the firmware to a new board. Test checks a board that already has it.\n\n"
                  "First time on a new board? Before the adapter goes on, power it alone and check TP5 reads 3.3 V "
                  "and TP6 about 12 V, black on TP7.")
        self.refresh()
        self.choose(None)
        root.protocol("WM_DELETE_WINDOW", self.close)
        root.after(50, self._drain)

    # ---- layout

    def _build(self):
        pad = {"padx": 10, "pady": 4}
        ttk.Label(self.root, text=WIRING, wraplength=690, justify="left").pack(anchor="w", **pad)
        row = ttk.Frame(self.root); row.pack(fill="x", **pad)
        ttk.Label(row, text="Port").pack(side="left")
        self.port = ttk.Combobox(row, state="readonly", width=46); self.port.pack(side="left", padx=6)
        self.again = ttk.Button(row, text="Look again", command=self.refresh); self.again.pack(side="left")
        row = ttk.Frame(self.root); row.pack(fill="x", **pad)
        self.firmware_text = ttk.Label(row); self.firmware_text.pack(side="left")
        self.other = ttk.Button(row, text="Use another file", command=self.browse); self.other.pack(side="left", padx=6)
        self.erase = tk.BooleanVar()
        self.wipe = ttk.Checkbutton(row, text="Wipe the board first", variable=self.erase); self.wipe.pack(side="left", padx=6)
        row = ttk.Frame(self.root); row.pack(fill="x", **pad)
        self.b_flash = ttk.Button(row, text="Flash", command=self.flash); self.b_flash.pack(side="left")
        self.b_test = ttk.Button(row, text="Test", command=self.test); self.b_test.pack(side="left", padx=6)
        self.b_log = ttk.Button(row, text="Watch the log", command=self.watch_log); self.b_log.pack(side="left")
        self.b_stop = ttk.Button(row, text="Stop", command=self.stop.set, state="disabled"); self.b_stop.pack(side="left", padx=6)
        self.b_save = ttk.Button(row, text="Save results", command=self.save, state="disabled"); self.b_save.pack(side="right")
        self.bar = ttk.Progressbar(self.root, maximum=1.0); self.bar.pack(fill="x", **pad)

        # What to do now, in one place, with its buttons
        self.panel = tk.Frame(self.root, bg="#fff6dd", bd=1, relief="solid"); self.panel.pack(fill="x", **pad)
        self.title = tk.Label(self.panel, bg="#fff6dd", fg="#222", font=("Segoe UI", 11, "bold"), anchor="w"); self.title.pack(fill="x", padx=10, pady=(6, 0))
        self.text = tk.Label(self.panel, bg="#fff6dd", fg="#222", justify="left", anchor="nw", wraplength=670, height=8); self.text.pack(fill="x", padx=10)
        row = tk.Frame(self.panel, bg="#fff6dd"); row.pack(fill="x", padx=10, pady=(0, 8))
        self.live = tk.Label(row, bg="#fff6dd", fg="#8a5a00", font=("Segoe UI", 11), anchor="w"); self.live.pack(side="right")
        self.choices = [ttk.Button(row, text=t, command=lambda v=v: self.answers.put(v), state="disabled")
                        for t, v in (("Yes", True), ("No", False), ("Skip", None))]
        for b in self.choices:
            b.pack(side="left", padx=(0, 6))

        self.table = ttk.Treeview(self.root, columns=("outcome", "detail"), height=9)
        for column, heading, width in (("#0", "Check", 180), ("outcome", "Result", 70), ("detail", "", 430)):
            self.table.heading(column, text=heading, anchor="w"); self.table.column(column, width=width, stretch=column == "detail")
        self.table.tag_configure(PASS, foreground="#1a7a1a"); self.table.tag_configure(FAIL, foreground="#b00020")
        self.table.pack(fill="both", expand=True, **pad)
        self.log_box = tk.Text(self.root, height=7, state="disabled", font=("Consolas", 9), wrap="none"); self.log_box.pack(fill="both", expand=True, **pad)

    # ---- from the work thread to the window

    def on_ui(self, work, *args):
        self.jobs.put((work, args))

    def _drain(self):
        for _ in range(200):
            try:
                work, args = self.jobs.get_nowait()
            except queue.Empty:
                break
            work(*args)
        self.root.after(50, self._drain)

    def _log(self, line):
        b = self.log_box
        b.configure(state="normal"); b.insert("end", line + "\n")
        if int(b.index("end").split(".")[0]) > 2000:
            b.delete("1.0", "500.0")
        b.see("end"); b.configure(state="disabled")

    def _say(self, title, text, choices=()):
        self.title["text"], self.text["text"], self.live["text"] = title, text, ""
        for b in self.choices:
            b["state"] = "normal" if b["text"] in choices else "disabled"

    def _row(self, result):
        self.results.append(result)
        item = self.table.insert("", "end", text=result.title, values=(result.outcome, result.detail), tags=(result.outcome,))
        self.table.see(item)

    # ---- the operator, called from the work thread

    def _answer(self, seconds):
        end = time.monotonic() + seconds
        while True:
            if self.stop.is_set():
                raise Cancelled()
            try:
                return True, self.answers.get(timeout=min(0.1, max(0.01, seconds)))
            except queue.Empty:
                if time.monotonic() >= end:
                    return False, None

    def _fresh(self):
        while not self.answers.empty():
            self.answers.get_nowait()

    def ask(self, title, text):
        self._fresh()
        self.on_ui(self._say, title, text, ("Yes", "No", "Skip"))
        try:
            while True:
                given, answer = self._answer(1)
                if given:
                    return answer
        finally:
            self.on_ui(self._say, "Working", "")

    def watch(self, title, text, look, yes_no=False, every=0.3):
        self._fresh()
        self.on_ui(self._say, title, text, ("Yes", "No", "Skip") if yes_no else ("Skip",))
        try:
            while True:
                done, words = look()
                self.on_ui(self.live.configure, {"text": words})
                if done:
                    return True
                given, answer = self._answer(every)
                if given:
                    return answer
        finally:
            self.on_ui(self._say, "Working", "")

    # ---- buttons

    def refresh(self):
        found = ports()
        self.devices = [d for d, _ in found]
        self.port["values"] = ["%s  %s" % (d, "" if d in w else w) if d not in w else w for d, w in found]
        if found:
            self.port.current(0)
        else:
            self.port.set("")
            self._say("No serial port", "Plug the USB-serial adapter in, then Look again.")

    def choose(self, path):
        try:
            self.firmware = Firmware(path)
            self.app_file = path
            self.firmware_text["text"] = "Firmware %s%s" % (self.firmware.version, " (your file)" if path else " (packed in)")
        except (NotFirmware, OSError) as e:
            if path:
                messagebox.showerror("16M Box Tool", str(e))
                return
            self.firmware = None
            self.firmware_text["text"] = "No firmware packed in"

    def browse(self):
        path = filedialog.askopenfilename(title="firmware.bin", filetypes=[("Firmware", "*.bin"), ("All files", "*.*")])
        if path:
            self.choose(path)

    def _start(self, work):
        i = self.port.current()
        if self.busy:
            return
        if i < 0:
            messagebox.showinfo("16M Box Tool", "Pick the adapter's port first.")
            return
        self.busy = True
        self.stop.clear()
        self._controls(False)
        threading.Thread(target=self._guarded, args=(work, self.devices[i]), daemon=True).start()

    def _guarded(self, work, port):
        try:
            work(port)
        except Cancelled:
            self.on_ui(self._say, "Stopped", "")
        except Exception as e:
            self.on_ui(self._say, "That did not work", str(e) or type(e).__name__)
        finally:
            self.on_ui(self._finish)

    def _finish(self):
        self.busy = False
        self._controls(True)

    def _controls(self, on):
        for b in (self.b_flash, self.b_test, self.b_log, self.again, self.other, self.wipe):
            b["state"] = "normal" if on else "disabled"
        self.port["state"] = "readonly" if on else "disabled"
        self.b_stop["state"] = "disabled" if on else "normal"
        self.b_save["state"] = "normal" if on and self.results else "disabled"

    def flash(self):
        if not self.firmware:
            return messagebox.showinfo("16M Box Tool", "Choose a firmware file first.")
        firmware, erase = self.firmware, self.erase.get()
        self.bar["value"] = 0

        def work(port):
            from .flash import flash
            log = lambda s: self.on_ui(self._log, s)
            flash(port, firmware, log=log, say=lambda s: self.on_ui(self._say, "Flashing", s),
                  progress=lambda f: self.on_ui(self.bar.configure, {"value": f}), cancelled=self.stop.is_set, erase=erase)
            self.on_ui(self._say, "Written and checked", "Now tap RESET (SW1, by the 4-pin header) to start it.")
            with Link(port, log, self.stop.is_set) as link:
                ok = wait_for_start(link)
            self.on_ui(self._say, *(("The box is running", "Version %s is in. Click Test." % firmware.version) if ok else
                                    ("Not started yet", "The firmware is in, but the box has said nothing. Tap RESET, then click Test.")))
        self._start(work)

    def test(self):
        self.table.delete(*self.table.get_children())
        self.results, self.info = [], {}
        expected = self.firmware.version if self.firmware else None

        def work(port):
            self.on_ui(self._say, "Testing", "The first few checks run by themselves.")
            with Link(port, lambda s: self.on_ui(self._log, s), self.stop.is_set) as link:
                bench = Bench(link, self, expected)
                try:
                    results = bench.run(finished=lambda r: self.on_ui(self._row, r))
                finally:
                    self.info = bench.info
            self.on_ui(self._say, "Finished: " + report.verdict(results), "Save results keeps a text file for this board.")
        self._start(work)

    def watch_log(self):
        def work(port):
            self.on_ui(self._say, "Watching the log", "What the box is saying appears below. Stop when you have seen enough.")
            with Link(port, lambda s: self.on_ui(self._log, s), self.stop.is_set) as link:
                while True:
                    for _ in link.lines(3600):
                        pass
        self._start(work)

    def save(self):
        path = filedialog.asksaveasfilename(initialfile=report.file_name(self.info), defaultextension=".txt")
        if path:
            with open(path, "w", encoding="utf-8") as f:
                f.write(report.text(self.results, self.info, __version__))

    def close(self):
        if self.busy and not messagebox.askokcancel("16M Box Tool", "Stop what it is doing and close?"):
            return
        self.stop.set()
        self.root.destroy()


def main():
    root = tk.Tk()
    Window(root)
    root.mainloop()
    return 0
