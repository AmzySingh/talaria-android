#!/usr/bin/env python3
"""Sending, on the emulator: may have arrived, words added to a running task, a restart of the phone, a full phone."""
import datetime
import os
import sys
import time

from drive import FAKE_PORT, android_started, app_crashes, adb, clear_field, find, has, screenshot, shell, tap, type_text, wait, add_first_agent

FIFO, LOG, OLD, NEW = sys.argv[1:5]
PKG = "app.talaria.staging"
OUT = os.environ.get("OUT", ".")
res = []


def check(name, ok, d=""):
    res.append(bool(ok))
    print(("PASS " if ok else "FAIL ") + name + (" - " + str(d)[:200] if d else ""), flush=True)


def fake(s):
    with open(FIFO, "w") as f:
        f.write(s + "\n")
    time.sleep(0.8)


def launch():
    for _ in range(12):
        shell(f"am start -n {PKG}/app.talaria.MainActivity")
        time.sleep(5)
        if has(text="Wait"):
            tap(text="Wait")
            time.sleep(3)
        if has(rid="firstRunStart") or has(rid="newChat") or has(rid="composer"):
            return


def runs():
    return sum(l.startswith("RUN ") for l in open(LOG).read().splitlines())


def looks():
    return sum("/api/model/options" in l for l in open(LOG).read().splitlines())


def hide_keyboard():
    time.sleep(1)
    if "mInputShown=true" in shell("dumpsys input_method"):
        shell("input keyevent KEYCODE_BACK")


def ask(t):
    was = runs()
    tap(rid="composer"); clear_field(); type_text(t); tap(rid="send")
    end = time.time() + 20
    while runs() == was and time.time() < end:
        time.sleep(0.3)
    hide_keyboard()


adb("uninstall", PKG, check=False)
adb("install", "-r", OLD)
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
launch()
add_first_agent()
print(adb("install", "-r", NEW).strip().splitlines()[-1])
v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
check("updated", os.environ["WANT"] in v, v)
PIN = "1111"


def share(text, extra=""):
    shell(f"am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT '{text}' {extra} -n {PKG}/app.talaria.MainActivity")
    time.sleep(4)


def home():
    shell("input keyevent KEYCODE_HOME"); time.sleep(3)


def back():
    shell("input keyevent KEYCODE_BACK"); time.sleep(2)


def unlock():
    for _ in range(3):
        if has(contains="Unlock Talaria") or has(contains="PIN"):
            type_text(PIN); shell("input keyevent KEYCODE_ENTER"); time.sleep(4)
        if not has(contains="Talaria is locked") and not has(contains="Unlock Talaria"):
            return
        if has(rid="unlock"):
            tap(rid="unlock"); time.sleep(3)


def to_list():
    for _ in range(6):
        if has(rid="newChat"):
            return
        back()
    launch()


def booted():
    adb("wait-for-device")
    for _ in range(120):
        if shell("getprop sys.boot_completed 2>/dev/null || true").strip() == "1":
            break
        time.sleep(2)
    if os.environ.get("NOSNAP"): shell("service call window 137 i32 0")  # what the runner set lasts until a restart
    android_started()
    for _ in range(40):
        if "up" in shell(f"echo -n | nc -w 2 10.0.2.2 {FAKE_PORT} && echo up || true"):
            break
        time.sleep(3)


def new_chat():
    to_list(); tap(rid="newChat"); wait(rid="composer", timeout=20); hide_keyboard(); time.sleep(1)


def say(t):
    tap(rid="composer"); clear_field(); type_text(t); hide_keyboard(); tap(rid="send"); time.sleep(1)


launch(); wait(rid="newChat", timeout=30)
check("agent_and_key_kept", not has(contains="rejected"))
# ---- the answer is lost ----
new_chat(); fake("answer 502"); n = runs(); say("hello once"); end = time.time() + 40
while runs() == n and time.time() < end: time.sleep(0.5)
fake("offline"); wait(contains="May have arrived", timeout=240); check("may_have_arrived", not has(contains="Not sent")); screenshot(f"{OUT}/send-maybe.png")
fake("online"); time.sleep(3); tap(rid="fix"); time.sleep(8); check("done_once", runs() == n + 1, (runs(), n)); fake("finish All good."); wait(contains="All good.", timeout=40); check("answered", True)
# ---- no connection at all ----
new_chat(); shell("cmd connectivity airplane-mode enable"); time.sleep(6); n = runs(); say("hello never"); wait(rid="takeBack", timeout=90); check("certain_is_not_sent", has(contains="Not sent") and not has(contains="May have arrived")); screenshot(f"{OUT}/send-notsent.png")
shell("cmd connectivity airplane-mode disable"); time.sleep(12); tap(rid="takeBack"); time.sleep(2); check("back_in_the_box", "hello never" in (find(rid="composer").get("text") or "")); hide_keyboard(); tap(rid="composer"); clear_field(); clear_field(); hide_keyboard()
# ---- adding to a running task ----
new_chat(); n = runs(); say("hello task"); time.sleep(6); check("running", runs() == n + 1); fake("delta Working on it.")
say("also this"); time.sleep(3); check("added", sum("/steer" in l for l in open(LOG).read().splitlines()) == 1 and "also this" not in (find(rid="composer").get("text") or "") and not has(contains="may have been added"))
fake("dropsteer"); say("maybe this"); wait(contains="This may have been added", timeout=30); from_screen = __import__("drive").screen_text(); check("told", any("maybe this" in t.lower() for t in from_screen) and has(text="Copy") and has(text="Dismiss") and not has(contains="Not added"), from_screen[-8:]); screenshot(f"{OUT}/send-added.png")
check("box_empty", "maybe this" not in (find(rid="composer").get("text") or "").lower()); posts = sum("/steer" in l for l in open(LOG).read().splitlines())
shell(f"am force-stop {PKG}"); time.sleep(2); launch(); wait(rid="newChat", timeout=30); tap(contains="hello task"); wait(contains="This may have been added", timeout=30); check("told_after_a_kill", True)
check("posted_once", sum("/steer" in l for l in open(LOG).read().splitlines()) == posts, posts)
# (Android 16's keyboard may begin with a capital: looked for without regard to it.)
fake("nosteer"); say("too late"); time.sleep(5); box = find(rid="composer").get("text") or ""; check("refused_is_back_in_the_box", "too late" in box.lower(), box or __import__("drive").screen_text()[-8:]); hide_keyboard(); tap(rid="composer"); clear_field(); hide_keyboard()
# The chat never shows the words: the notice stays until it is dismissed.
fake("loseadded"); fake("finish Task done."); wait(contains="Task done.", timeout=40); time.sleep(3); check("stays_after_the_task", has(contains="This may have been added")); tap(rid="dismissAdded"); time.sleep(2); check("dismissed", not has(contains="This may have been added"))
shell(f"am force-stop {PKG}"); time.sleep(1); launch(); wait(rid="newChat", timeout=30); tap(contains="hello task"); time.sleep(5); check("stays_dismissed", not has(contains="This may have been added")); to_list()
# The chat has the words with Hermes's own mark: the notice goes, and it is a message, once.
new_chat(); say("hello again"); time.sleep(6); fake("delta Working on it."); fake("dropsteer"); say("found later"); wait(contains="This may have been added", timeout=30)
fake("finish Found it."); wait(contains="Found it.", timeout=40); time.sleep(5); seen = [t for t in __import__("drive").screen_text() if t.lower() == "found later"]
check("found_in_the_chat", not has(contains="This may have been added") and len(seen) == 1, seen); to_list()
# ---- a full phone ----
new_chat(); n = runs(); free = shell("df -k /data | tail -1").split(); shell("dd if=/dev/zero of=/data/local/tmp/fill bs=1048576 count=20000 2>/dev/null; dd if=/dev/zero of=/data/local/tmp/fill2 bs=1024 count=20000 2>/dev/null; true")
# Not as root: Android keeps a little room for itself that no app gets, as on a real full phone. Without it Android itself can crash.
try:  # whatever happens the phone is emptied again: a full one lets nothing be installed, not even by the next script
    room = shell("stat -f -c '%f %a, of %S bytes' /data").strip(); check("the_phone_is_really_full", int(room.split()[1].rstrip(",")) < 50, f"blocks free and free for apps: {room}")
    say("hello full"); time.sleep(8); alive = shell(f"pidof {PKG} || true").strip() != ""; seen = has(contains="Not sent") or has(contains="hello full"); screenshot(f"{OUT}/send-full.png")
finally:
    shell("rm -f /data/local/tmp/fill /data/local/tmp/fill2")
time.sleep(3); print("full phone:", free[3] if len(free) > 3 else free, "KB were free; app alive:", alive, "; runs:", runs() - n)
check("full_phone_no_crash", alive); check("full_phone_words_kept", seen or runs() == n + 1)
fake("finish ok."); time.sleep(4)
def net():
    """The emulator can come back without a network: not the app's fault."""
    for i in range(60):
        if "up" in shell(f"echo -n | nc -w 2 10.0.2.2 {FAKE_PORT} && echo up"): return
        if i % 15 == 14: shell("cmd connectivity airplane-mode enable"); time.sleep(4); shell("cmd connectivity airplane-mode disable")
        time.sleep(3)
    raise SystemExit("no network after the restart")


# ---- a restart of the phone ends the key ----
launch(); time.sleep(3); new_chat(); fake("answer 504"); n = runs(); say("hello reboot"); end = time.time() + 40
while runs() == n and time.time() < end: time.sleep(0.5)
fake("offline"); wait(contains="May have arrived", timeout=240); adb("reboot", check=False); time.sleep(20); booted(); fake("online"); net(); time.sleep(2); launch(); time.sleep(6); to_list(); time.sleep(3)
tap(contains="hello reboot") if has(contains="hello reboot") else tap(rid="newChat"); time.sleep(5); hide_keyboard()
check("after_a_restart_it_is_over", has(contains="It may have arrived.") and has(contains="Check the chat.") and not has(rid="fix") and not has(contains="Try again"), __import__("drive").screen_text()[:14]); check("nothing_went_out_by_itself", runs() == n + 1, (runs(), n)); screenshot(f"{OUT}/send-reboot.png")
tap(rid="takeBack"); time.sleep(3); check("says_check_the_chat", has(contains="may have arrived after all")); tap(text="OK"); time.sleep(1); check("words_back", "hello reboot" in (find(rid="composer").get("text") or ""))
check("no_crash", app_crashes() == 0)
print(f"{sum(res)}/{len(res)} passed")
