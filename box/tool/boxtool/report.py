"""One board's results as a text file worth keeping."""
from datetime import datetime

from .checks import FAIL, SKIP


def verdict(results):
    failed = sum(r.outcome == FAIL for r in results)
    skipped = sum(r.outcome == SKIP for r in results)
    if failed:
        return "%d failed" % failed
    return "all passed" if not skipped else "nothing failed, %d skipped" % skipped


def text(results, info, tool_version):
    head = ["16M Box bench test", datetime.now().strftime("%Y-%m-%d %H:%M"),
            "MAC %s, firmware %s, tool %s" % (info.get("mac", "?"), info.get("version", "?"), tool_version), ""]
    width = max([len(r.title) for r in results] or [0])
    rows = ["%-*s  %-7s  %s" % (width, r.title, r.outcome, r.detail) for r in results]
    return "\n".join(head + [r.rstrip() for r in rows] + ["", "Result: " + verdict(results), ""])


def file_name(info):
    return "16m_box_%s_%s.txt" % (info.get("mac", "unknown"), datetime.now().strftime("%Y%m%d_%H%M"))
