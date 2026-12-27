#!/usr/bin/env python3
"""Words shared from another app, the app lock over them, rows that wait, search, find, Tailscale off, ask again, and large text.

Usage: share15.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
"""
import datetime
import os
import sys
import time

from drive import app_crashes, adb, clear_field, find, has, screen_text, screenshot, shell, tap, type_text, wait, add_first_agent, open_app_settings, open_search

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


def find_words(words):
    """Find and Outline are one screen (0.0.5): the words there, then the first match, over which the bar stands."""
    tap(rid="openFind"); wait(rid="chatFind", timeout=10); tap(rid="chatFind"); type_text(words); wait(rid="foundMatch", timeout=15)
    hide_keyboard(); tap(rid="foundMatch"); wait(rid="findText", timeout=10); time.sleep(2)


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


def is_locked():
    return has(rid="unlock") or has(contains="Unlock Talaria") or has(contains="Talaria is locked")


def to_list():
    for _ in range(6):
        if has(rid="newChat"):
            return
        back()
    launch()


launch(); wait(rid="newChat", timeout=30)
check("agent_and_key_kept", not has(contains="rejected"))
# ---- share ----
q = shell(f"cmd package query-activities -a android.intent.action.SEND -t text/plain --components | grep {PKG}")
check("offered_for_text", "MainActivity" in q, q.strip())
check("also_for_images", PKG in shell("cmd package query-activities -a android.intent.action.SEND -t image/png --components"))
share("https://example.com/shared one")
check("sheet", has(text="Share with") and has(contains="https://example.com/shared one")); screenshot(f"{OUT}/e15-share.png")
if int(shell("getprop ro.build.version.sdk")) >= 36: print("sideways not looked at: Android 16 can't be turned here (drive.py)")
else:
    shell("settings put system accelerometer_rotation 0"); shell("settings put system user_rotation 1"); time.sleep(4)
    check("rotation_keeps_it", has(text="Share with")); shell("settings put system user_rotation 0"); time.sleep(4)
home(); pid = shell(f"pidof {PKG}").strip(); shell(f"am kill {PKG}"); time.sleep(2)
check("killed", shell(f"pidof {PKG} || true").strip() != pid)
shell(f"monkey -p {PKG} -c android.intent.category.LAUNCHER 1"); time.sleep(8)
check("process_death_keeps_it", has(text="Share with") and has(contains="shared one"))
tap(text="Local"); time.sleep(3)
hide_keyboard()
check("lands_in_the_box", "https://example.com/shared one" == (find(rid="composer").get("text") or ""), find(rid="composer").get("text"))
check("nothing_sent", runs() == 0)
home(); shell(f"am kill {PKG}"); time.sleep(2); shell(f"monkey -p {PKG} -c android.intent.category.LAUNCHER 1"); time.sleep(8)
check("answered_once", not has(text="Share with"))
to_list(); tap(rid="newChat"); wait(rid="composer", timeout=15); hide_keyboard()
check("not_doubled", "https://example.com/shared one" == (find(rid="composer").get("text") or ""))
share("second text")
tap(text="Local"); time.sleep(2); check("asks_before_adding", has(contains="Add it to your draft?")); tap(text="Add it"); time.sleep(3); hide_keyboard()
t = find(rid="composer").get("text") or ""; check("draft_kept_and_added", t.startswith("https://example.com/shared one") and t.endswith("second text"), t)
share("from recents", "-f 0x00100000"); check("not_replayed_from_recents", not has(text="Share with"))
# other apps can't choose a chat, and odd extras don't crash
share("hostile", "--es agent agent-0 --es session x --es app.talaria.AGENT a --es app.talaria.SESSION b"); check("only_the_sheet", has(text="Share with")); back()
check("dismissed", not has(text="Share with"))
shell(f"am start -a android.intent.action.SEND -t text/plain --ei android.intent.extra.TEXT 7 -n {PKG}/app.talaria.MainActivity"); time.sleep(3)
check("odd_extra_says_so", not has(text="Share with")); check("alive", shell(f"pidof {PKG}").strip() != "")
share("see @file:notes.txt please"); check("commands_switched_off", has(contains="@ file:notes.txt") and has(contains="They are switched off")); back()
# ---- app lock ----
to_list(); shell(f"locksettings set-pin {PIN}"); open_app_settings(); time.sleep(1)
check("no_push_settings", not has(contains="ntfy") and not has(text="Turn on")); screenshot(f"{OUT}/e15-settings.png")
tap(rid="appLockSwitch"); time.sleep(2); shell(f"am force-stop {PKG}"); share("secret words")
check("locked_shows_nothing", is_locked() and not has(text="Share with") and not has(contains="secret words"), screen_text()[:6])
unlock(); time.sleep(2); check("sheet_after_unlock", has(text="Share with") and has(contains="secret words")); back()
share("again"); check("sheet_again", has(text="Share with")); home(); time.sleep(33); launch(); time.sleep(2)
check("locks_over_the_sheet", is_locked() and not has(text="Share with"), screen_text()[:6]); unlock(); time.sleep(2)
check("still_there", has(text="Share with")); back(); to_list()
open_app_settings(); tap(rid="appLockSwitch"); time.sleep(3)
asked = has(contains="Confirm it's you") or has(contains="PIN"); check("turning_it_off_asks", asked, screen_text()[:6])
if asked: type_text(PIN); shell("input keyevent KEYCODE_ENTER"); time.sleep(4)
n = find(rid="appLockSwitch"); check("lock_off_again", n is not None and n.get("checked") == "false"); shell(f"locksettings clear --old {PIN}"); to_list()
# ---- rows, edit and ask again, find ----
tap(rid="newChat"); wait(rid="composer", timeout=15); hide_keyboard(); tap(rid="composer"); clear_field(); clear_field(); hide_keyboard()
ask("hello row"); fake("approval"); wait(rid="approvalCard", timeout=20); to_list(); wait(contains="Needs your approval", timeout=15); screenshot(f"{OUT}/e15-row.png")
check("row_needs_approval", True)
fake("settle"); wait(contains="Working", timeout=15); fake("clarify"); wait(contains="Has a question", timeout=15); check("row_has_a_question", True)
fake("settle"); fake("finish All good here."); time.sleep(6); tap(contains="hello row"); wait(contains="All good here.", timeout=20); n = runs()
tap(contains="Ask again"); time.sleep(2); hide_keyboard()
check("edit_puts_it_in_the_box", (find(rid="composer").get("text") or "") == "hello row" and runs() == n, find(rid="composer").get("text"))
check("no_send_again", not has(contains="Send again"))
find_words("good")
check("find", has(contains="1 of 1 in all 2 messages.")); screenshot(f"{OUT}/e15-find.png")
back(); back() if has(rid="findText") else None; to_list()
check("row_draft", has(text="Draft")); screenshot(f"{OUT}/e15-draft.png")
open_search(); type_text("zzz"); time.sleep(2); check("search_says_what", has(contains="Searched all")); hide_keyboard(); tap(rid="closeSearch")
# ---- Tailscale: this phone has no VPN ----
fake("offline"); shell("input swipe 500 900 500 1800 300"); time.sleep(25); wait(contains="Tailscale is off", timeout=40); screenshot(f"{OUT}/e15-tailscale.png")
check("tailscale_off_said", True); tap(rid="openTailscale"); time.sleep(4); top = shell("dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity'")
check("opens_something_or_says_so", PKG not in top or has(contains="couldn't open Tailscale"), top.strip()); fake("online"); launch(); time.sleep(2); to_list()
shell("input swipe 500 900 500 1800 300"); time.sleep(8)
shell("cmd connectivity airplane-mode enable"); time.sleep(5); shell("input swipe 500 900 500 1800 300"); time.sleep(20)
check("no_network_is_not_tailscale", has(contains="Local is unreachable") and not has(contains="Tailscale is off"), screen_text()[:12]); shell("cmd connectivity airplane-mode disable"); time.sleep(15)
# ---- small screen, huge text ----
shell("settings put system font_scale 2.0"); shell("wm density 540"); time.sleep(3); launch(); time.sleep(4); to_list(); screenshot(f"{OUT}/e15-large-list.png")
share("A long text that somebody shared with Talaria, over several lines"); screenshot(f"{OUT}/e15-large-share.png"); check("large_sheet", has(text="Share with")); back()
to_list(); tap(contains="hello row"); wait(rid="composer", timeout=20); hide_keyboard(); find_words("good")
screenshot(f"{OUT}/e15-large-find.png"); check("large_find", has(rid="findNext") and has(rid="findClose"))
shell("settings put system font_scale 1.0"); shell("wm density reset")
check("no_crash", app_crashes() == 0)
print(f"{sum(res)}/{len(res)} passed")
