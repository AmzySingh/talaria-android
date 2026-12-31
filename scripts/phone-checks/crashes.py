"""Whose crash is it? Read from the process Android names in its record, never from Talaria's name turning up somewhere in it:
another app's crash, or Android's own, can mention Talaria (the app in front, a notification, a window) without being its crash.

Run by itself, `python3 crashes.py` checks these rules on records as Android writes them."""
import re

PKG = "app.talaria"
KINDS = re.compile("anr|crash|wtf|native|tombstone", re.I)


def is_ours(process, pkg=PKG):
    """The app itself, a build of it (.debug, .staging) or a second process of it (:name). Not another app that starts with the name."""
    return bool(re.fullmatch(re.escape(pkg) + r"(\.debug|\.staging)?(:\S+)?", process))


def crashed_process(record):
    """The process a crash record is about, or None if it names none."""
    for line in (r"^Process: *([^\s,]+)", r"^Cmdline: *(\S+)", r">>> *(\S+).*?<<<"):
        m = re.search(line, record, re.M)
        if m: return m.group(1)
    return None


def in_records(box, since, pkg=PKG):
    """The app's first crash or freeze in Android's kept records (`dumpsys dropbox --print`) since that phone time, or None."""
    for e in re.split(r"\n=+\n", box):
        m = re.match(r"\s*(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d)\s+(\S+)", e)
        if not m or m.group(1) < since or not KINDS.search(m.group(2)): continue
        process = crashed_process(e)
        # A record that names no process at all is in doubt, and doubt counts as the app's.
        if is_ours(process, pkg) if process else pkg in e: return " ".join(m.groups())
    return None


def in_log(log, pkg=PKG):
    """The app's crashes and freezes in the phone's log, each as its own words."""
    lines, found = log.splitlines(), []
    for i, line in enumerate(lines):
        if "FATAL EXCEPTION IN SYSTEM PROCESS" in line: continue  # Android itself; it names no process
        elif "FATAL EXCEPTION" in line:
            # The process is on one of the next lines, with other apps' lines sometimes in between.
            m = next((m for x in lines[i + 1:i + 8] if (m := re.search(r"Process: *([^\s,]+)", x))), None)
            ours = is_ours(m.group(1), pkg) if m else any(pkg in x for x in lines[i:i + 4])
        elif m := re.search(r"\bANR in (\S+)", line): ours = is_ours(m.group(1), pkg)
        elif m := re.search(r"Fatal signal .*\bpid \d+ \(([^)]*)\)", line): ours = is_ours(m.group(1), pkg)
        else: continue
        if ours: found.append(line.strip())
    return found


def _check():
    at = "2026-12-31 09:00:00"
    def box(tag, body, when=at): return f"Drop box contents: 1 entries\n\n========================================\n{when} {tag} (text, 99 bytes)\n{body}\n"
    def java(process): return f"E AndroidRuntime: FATAL EXCEPTION: main\nE AndroidRuntime: Process: {process}, PID: 42\nE AndroidRuntime: java.lang.Error: {PKG}\n"
    stone = "*** *** ***\nCmdline: %s\npid: 1, tid: 2, name: Render  >>> %s <<<\n"
    ours, other = "Process: app.talaria\nPID: 42\n\njava.lang.Error", "Process: com.android.systemui\nPID: 7\n\njava.lang.Error: app.talaria"
    rules = {
        "our crash": in_records(box("data_app_crash", ours), at),
        "our second process": in_records(box("data_app_anr", ours.replace("talaria", "talaria:x", 1)), at),
        "a debug build": in_records(box("data_app_crash", ours.replace("talaria", "talaria.debug", 1)), at),
        "our native crash": in_records(box("SYSTEM_TOMBSTONE", stone % (PKG, PKG)), at),
        "no process named": in_records(box("SYSTEM_TOMBSTONE", "unreadable app.talaria"), at),
        "another's that names us": not in_records(box("system_app_crash", other), at),
        "another's native crash": not in_records(box("SYSTEM_TOMBSTONE", stone % ("surfaceflinger", "surfaceflinger") + PKG), at),
        "Android's own complaint": not in_records(box("system_server_wtf", "Process: system_server\n" + PKG), at),
        "an app with a longer name": not in_records(box("data_app_crash", ours.replace("talaria", "talariax", 1)), at),
        "before the script": not in_records(box("data_app_crash", ours, "2026-12-31 08:59:59"), at),
        "not a crash": not in_records(box("data_app_strictmode", ours), at),
        "log: ours": len(in_log(java(PKG))) == 1,
        "log: another's that names us": not in_log(java("com.android.systemui")),
        "log: Android's own": not in_log(f"E AndroidRuntime: *** FATAL EXCEPTION IN SYSTEM PROCESS: main\nE AndroidRuntime: {PKG}"),
        "log: another's line in between": len(in_log(java(PKG).replace("main\n", "main\nI other: x\nI other: y\nI other: z\n"))) == 1,
        "log: our freeze": len(in_log(f"E ActivityManager: ANR in {PKG} (app.talaria/.MainActivity)")) == 1,
        "log: another's freeze": not in_log(f"E ActivityManager: ANR in com.other ({PKG})"),
        "log: our signal": len(in_log(f"F libc: Fatal signal 11 (SIGSEGV), code 1 in tid 9 (Render), pid 9 ({PKG})")) == 1,
        "log: another's signal": not in_log("F libc: Fatal signal 6 (SIGABRT), code -1 in tid 9 (app.talaria), pid 9 (surfaceflinger)"),
    }
    wrong = [name for name, right in rules.items() if not right]
    print(f"{len(rules) - len(wrong)} of {len(rules)} right" + "".join(f"\nWRONG {w}" for w in wrong))
    raise SystemExit(bool(wrong))


if __name__ == "__main__": _check()
