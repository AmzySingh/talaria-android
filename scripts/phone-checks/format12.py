#!/usr/bin/env python3
"""An update with a draft kept and a message on its way, then a reply with sources, and archiving while a task runs.

Usage: format12.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
"""
import os
import sys
import time

from drive import app_crashes, adb, clear_field, find, has, screenshot, shell, tap, type_text, wait, add_first_agent

FIFO, LOG, OLD, NEW = sys.argv[1:5]
PKG = "app.talaria.staging"
OUT = os.environ.get("OUT", ".")
res = []


def fake(c):
    open(FIFO, "w").write(c + "\n")
    time.sleep(0.5)


def check(n, ok, d=""):
    res.append((n, bool(ok)))
    print(("PASS " if ok else "FAIL ") + n + (" - " + str(d)[:200] if d else ""), flush=True)


def launch():
    for _ in range(12):
        shell(f"am start -n {PKG}/app.talaria.MainActivity")
        time.sleep(5)
        if has(text="Wait"):
            tap(text="Wait")
            time.sleep(3)
        if has(rid="firstRunStart") or has(rid="newChat") or has(rid="composer"):
            return


def to_list():
    for _ in range(5):
        if has(rid="newChat"):
            return
        shell("input keyevent KEYCODE_BACK")
        time.sleep(0.8)


def log():
    return open(LOG).read().splitlines()


adb("uninstall", PKG, check=False)
adb("install", "-r", OLD)
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
launch()
add_first_agent()
tap(text="Disk space on ci-1", timeout=20); wait(rid="composer"); tap(rid="composer"); type_text("kept draft"); time.sleep(1.5)
to_list()

# A send the old version had in flight when it was killed: admitted, but the reply never arrived.
fake("dropreply")
tap(rid="newChat"); wait(rid="composer"); tap(rid="composer"); type_text("sent by the old version"); fake("hold"); tap(rid="send")
time.sleep(1.5)
shell(f"am force-stop {PKG}")
runs = [l for l in log() if l.startswith("RUN")]
check("old_send_was_admitted", len(runs) == 1, runs)
print(adb("install", "-r", NEW).strip().splitlines()[-1])
fake("release")
v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
check("updated", os.environ["WANT"] in v, v)
launch()
wait(rid="newChat", timeout=30)
time.sleep(6)
check("old_send_not_sent_twice", len([l for l in log() if l.startswith("RUN")]) == 1 and not any("conflict" in l for l in log()), [l for l in log() if "/v1/runs" in l and "POST" in l][-3:])
check("agent_and_key_kept", has(text="Disk space on ci-1") and not has(contains="rejected"))
fake("finish old one done"); time.sleep(2)
to_list()
tap(text="Disk space on ci-1", timeout=20); wait(rid="composer"); time.sleep(1)
check("draft_kept", find(rid="composer").get("text") == "kept draft", find(rid="composer").get("text"))
to_list()

# ---- a formatted reply with sources ----
tap(rid="newChat"); wait(rid="composer"); time.sleep(2)
kb = shell("dumpsys input_method | grep -E 'mInputShown|inputShown'")
check("recent_chats", has(text="Carry on") and has(rid="agentChoice") is False)
check("keyboard_opens_for_a_new_chat", "true" in kb.lower(), kb.strip()[:80])
type_text("prices"); tap(rid="send")
wait(rid="liveLine", timeout=20)
check("note_sent", any("NOTE yes" in l for l in log()))
fake("sample"); wait(contains="Worked for", timeout=30)
# Over the keyboard the reply is longer than the screen: it starts under its question (#55), and its end, with the sources, is further down.
if not has(rid="sources"):
    check("a_long_reply_starts_under_its_question", has(text="prices") and has(contains="Short version"))
    if has(rid="jumpLatest"): tap(rid="jumpLatest")  # offered only from some way up
    else: shell("input swipe 540 1000 540 450 600")
wait(rid="sources", timeout=30)
shell("input keyevent KEYCODE_BACK") if not has(rid="sources") else None
check("sources_button", has(contains="5 sources") and not has(contains="Sources: HardwareDesk"))
screenshot(f"{OUT}/f12-reply.png")
tap(rid="sources"); time.sleep(2)
check("sources_sheet", has(contains="SSD Price Breaks 5X Barrier In Austria") and has(contains="Also mentioned without a link: TechForum, Reddit"))
screenshot(f"{OUT}/f12-sheet.png")
shell("input keyevent KEYCODE_BACK"); time.sleep(1)
check("only_the_agent_was_called", "hardwaredesk" not in shell("dumpsys connectivity | head -0; logcat -d | grep -i hardwaredesk | grep -i -E 'http|connect' | head -2"))
to_list()

# ---- archive with a task running ----
tap(text="Disk space on ci-1"); wait(rid="composer"); tap(rid="send"); wait(rid="liveLine", timeout=20)
tap(contains="Chat options"); wait(text="Archive"); tap(text="Archive"); wait(contains="This task is still running")
check("archive_asks", has(text="Stop and archive") and has(text="Archive anyway") and has(text="Cancel"))
screenshot(f"{OUT}/f12-archive.png")
tap(text="Cancel"); time.sleep(1)
check("cancel_does_nothing", not any(" PATCH " in l or "/stop " in l for l in log()) and has(rid="composer"))
tap(contains="Chat options"); wait(text="Delete…"); tap(text="Delete…"); time.sleep(1)
check("delete_refused_locally", not has(contains="Delete this chat?") and not any(" DELETE " in l for l in log()))
time.sleep(5)
tap(contains="Chat options"); wait(text="Archive"); tap(text="Archive"); wait(contains="This task is still running"); tap(text="Stop and archive")
wait(rid="newChat", timeout=40)
lines = [l for l in log() if "/stop " in l or " PATCH " in l]
check("stop_then_archive", len(lines) >= 2 and "/stop " in lines[0] and " PATCH " in lines[-1] and not has(text="Disk space on ci-1"), lines)
check("no_crash", app_crashes() == 0)
print(f"{sum(o for _, o in res)}/{len(res)} passed")
