#!/usr/bin/env python3
"""0.0.10 on the emulator: Next to read, Mark as read, a chat at work isn't deleted, and what the release before left on the phone.

With the release before: an answer is saved with a reminder of one day, and a PDF of three pages stands in the message box, not sent. After the update both
are there; the pages still go as three pictures. At the end of a chat stands the next unread one, with how many come after it; one that comes
while the owner reads moves no line and is found below the end. "Mark as read" in the list. Deleting a chat at work says why it can't be, and
opens it. Last, two days on by the phone's clock: "Still right" on the saved answer, its Undo, and kept after the app was ended.
Run against FakeHermes only.

Usage: next0010.py <fifo> <fake.log> <old.apk> <new.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
"""
import os
import re
import sys
import time

from drive import app_crashes, adb, add_first_agent, bounds, center, find, has, nodes, open_saved, screenshot, screen_text, shell, tap, type_text, wait

FIFO, LOG, OLD, NEW = sys.argv[1:5]
PKG = "app.talaria.staging"
OUT = os.environ.get("OUT", ".")
PDF = os.path.join(os.environ["FILES"], "three.pdf")  # made by make_files.py
DISK, ACL, FLEET = "Disk space on ci-1", "Tailscale ACL tidy-up", "Fleet security review"
LONG = "\\n\\n".join(f"Line {i} of the report, long enough to fill the phone's screen from one side to the other and a bit more." for i in range(1, 16))
res = []


def check(name, ok, d=""):
    res.append(bool(ok))
    print(("PASS " if ok else "FAIL ") + name + (" - " + str(d)[:240] if d else ""), flush=True)


def cmd(s):
    with open(FIFO, "w") as f:
        f.write(s + "\n")
    time.sleep(1)


def launch():
    for _ in range(12):
        shell(f"am start -n {PKG}/app.talaria.MainActivity"); time.sleep(5)
        if has(text="Wait"): tap(text="Wait"); time.sleep(3)
        if any(has(rid=r) for r in ("firstRunStart", "newChat", "composer")): return


def back(): shell("input keyevent KEYCODE_BACK"); time.sleep(1.5)


def hide_keyboard():
    time.sleep(1)
    if "mInputShown=true" in shell("dumpsys input_method"):
        shell("input keyevent KEYCODE_ESCAPE"); time.sleep(1)
        if "mInputShown=true" in shell("dumpsys input_method"): back()


def to_list():
    for _ in range(8):
        if has(rid="newChat"): return
        back()
    launch()


def runs(): return [l for l in open(LOG).read().splitlines() if l.startswith("RUN ")]


def seen(timeout=20, **what):
    try: wait(timeout=timeout, **what); return True
    except TimeoutError: return False


def send(text=None):
    n = len(runs())
    if text: tap(rid="composer"); type_text(text)
    hide_keyboard(); tap(rid="send"); end = time.time() + 30
    while len(runs()) == n and time.time() < end: time.sleep(0.3)
    hide_keyboard(); return len(runs()) == n + 1


def in_list(title):
    to_list()
    for _ in range(6):
        if has(contains=title): return
        shell("input swipe 540 1700 540 1000 400"); time.sleep(1)


def open_chat(title): in_list(title); tap(contains=title); wait(rid="composer", timeout=20); time.sleep(3); hide_keyboard()


def ends(title, words):
    """A task in that chat, which ends with the list in front."""
    open_chat(title); ok = send("how is it going?"); to_list(); time.sleep(2); cmd("finish " + words); time.sleep(4); return ok


def hold(title):
    in_list(title); x, y = center(find(contains=title)); shell(f"input swipe {x} {y} {x} {y} 900"); time.sleep(2)


def places():
    """Every paragraph of the reply and where it ends on the screen (the top one's start is cut off, at another place once a bar above it goes)."""
    return {n.get("text"): bounds(n)[3] for n in nodes() if (n.get("text") or "").startswith("Line ")}


def pdf_held():
    """The three pages in the message box: one chip since 0.0.10, a chip for each page before that."""
    return has(contains="three.pdf, page 1") or (has(contains="three.pdf") and has(contains="3 pages"))


def to_the_end():
    for _ in range(8):
        shell("input swipe 540 1500 540 700 250"); time.sleep(0.8)
    time.sleep(1)


# ---- what the release before leaves ----
adb("uninstall", PKG, check=False); adb("install", "-r", OLD); shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
launch(); add_first_agent()
tap(rid="newChat"); wait(rid="composer", timeout=20); send("Where does the backup go?"); cmd("pinboard"); wait(rid="answerMore", timeout=30)
tap(rid="answerMore"); time.sleep(1.5)
if not has(text="Save answer"): shell("input swipe 520 1600 520 900 400"); time.sleep(1)
tap(text="Save answer"); wait(text="Add details", timeout=15); tap(text="Add details"); wait(text="Saved on this phone", timeout=15)
hide_keyboard(); x, y = center([n for n in nodes() if n.get("class") == "android.widget.EditText"][1]); shell(f"input tap {x} {y}"); time.sleep(1); type_text("1"); time.sleep(1)
check("a_reminder_of_one_day", has(contains="Saved says so"), screen_text()[-8:]); hide_keyboard()
if not has(text="Save"): shell("input swipe 520 1600 520 900 400"); time.sleep(1)
tap(text="Save"); wait(text="Saved on this phone", gone=True, timeout=15)
adb("push", PDF, "/sdcard/Download/three.pdf"); shell("content call --uri content://media --method scan_file --arg /sdcard/Download/three.pdf"); time.sleep(2)
fid = re.findall(r"_id=(\d+), _display_name=three\.pdf", shell("content query --uri content://media/external/file --projection _id:_display_name"))[-1]
to_list(); u = f"content://media/external/file/{fid}"
shell(f"am start -a android.intent.action.SEND -d {u} -t application/pdf --eu android.intent.extra.STREAM {u} --grant-read-uri-permission -n {PKG}/app.talaria.MainActivity"); time.sleep(4)
tap(text="Local"); time.sleep(1)
if has(text="Add it"): tap(text="Add it")
if seen(timeout=30, text="OK"): tap(text="OK"); time.sleep(1)  # "may remember what you attach", over the chat
end = time.time() + 40
while not pdf_held() and time.time() < end: time.sleep(1)
time.sleep(2); hide_keyboard(); check("old_box_holds_the_pages", pdf_held(), screen_text()[-12:]); to_list()

# ---- the update ----
print(adb("install", "-r", NEW).strip().splitlines()[-1]); v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip(); check("updated", os.environ["WANT"] in v, v)
launch(); to_list(); wait(rid="newChat", timeout=30); check("agent_and_key_kept", not has(contains="rejected"))
tap(rid="newChat"); wait(rid="composer", timeout=20); hide_keyboard(); time.sleep(2)
check("pages_from_before_are_there", pdf_held(), screen_text()[-12:]); screenshot(f"{OUT}/n0010-kept-pages.png")
send(); time.sleep(4); check("and_go_as_three_pictures", "PICTURES 3 " in runs()[-1], runs()[-1][-160:]); cmd("finish Read."); time.sleep(4)

# ---- next to read ----
check("two_chats_ended", ends(ACL, "The old rules are gone.") and ends(FLEET, "Two keys are too old."))
open_chat(DISK); to_the_end()
check("next_at_the_end", has(rid="nextToRead") and has(contains=f"Next to read: {FLEET}, with Local. 1 more after this."), screen_text()[-8:]); screenshot(f"{OUT}/n0010-next.png")
tap(rid="nextToRead"); check("tap_opens_it", seen(contains="Two keys are too old.")); time.sleep(2); to_the_end()
check("then_the_next_one", has(contains=f"Next to read: {ACL}, with Local.") and not has(contains="more after this"), screen_text()[-8:])
back(); check("back_is_the_list", seen(rid="newChat")); time.sleep(2)

# ---- mark as read ----
hold(ACL); check("menu_offers_it", has(text="Mark as read") and not has(text="Mark as unread")); screenshot(f"{OUT}/n0010-menu.png"); tap(text="Mark as read"); time.sleep(3)
hold(ACL); check("it_is_read", has(text="Mark as unread") and not has(text="Mark as read")); back()
shell("input swipe 540 700 540 1500 300"); time.sleep(5); hold(ACL); check("and_stays_read", has(text="Mark as unread")); back()
hold(FLEET); check("the_one_opened_is_read_too", has(text="Mark as unread")); back()
open_chat(DISK); to_the_end(); check("nothing_left_to_offer", not has(rid="nextToRead"))

# ---- one that comes while reading: nothing moves ----
send("a long report, please"); cmd("finish " + LONG); time.sleep(5); to_list(); open_chat(ACL); check("asked_elsewhere", send("and now?")); open_chat(DISK); to_the_end()
before = places(); cmd("finish All rules are in place."); time.sleep(6); after = places()
check("no_line_moves", len(before) > 2 and all(after.get(k) == v for k, v in before.items()), [(k[:7], v, after.get(k)) for k, v in before.items()])  # one more may show where the bar was
for _ in range(3): shell("input swipe 540 1500 540 900 250"); time.sleep(1)
check("found_below_the_end", has(contains=f"Next to read: {ACL}, with Local."), screen_text()[-6:]); screenshot(f"{OUT}/n0010-below.png")
tap(rid="composer"); time.sleep(3); check("with_the_keyboard_it_isnt_over_the_box", not has(rid="nextToRead") or bounds(find(rid="nextToRead"))[3] <= bounds(find(rid="composer"))[1]); hide_keyboard()

# ---- a chat at work isn't deleted ----
open_chat(ACL); send("one more thing"); to_list(); time.sleep(2); n = sum(" DELETE " in l for l in open(LOG).read().splitlines()); hold(ACL); tap(text="Delete…"); time.sleep(2)
check("says_why_not", has(text="This task is still running") and has(text="Open the chat") and has(text="Cancel")); screenshot(f"{OUT}/n0010-busy.png")
tap(text="Open the chat"); check("and_opens_it", seen(rid="composer") and has(contains="one more thing")); check("nothing_deleted", sum(" DELETE " in l for l in open(LOG).read().splitlines()) == n)
cmd("finish Done."); time.sleep(4)

# ---- two days on: still right ----
shell("settings put global auto_time 0"); now = int(shell("date +%s")); shell(f"su 0 date @{now + 2 * 86400}"); time.sleep(1)
moved = int(shell("date +%s")) - now > 86400; check("clock_two_days_on", moved)
shell(f"am force-stop {PKG}"); launch(); to_list(); open_saved(); wait(rid="collected", timeout=15); tap(rid="savedTab-Answers"); time.sleep(1.5)
check("due_on_the_list", has(contains="Time to check again")); tap(contains="Backup is on the blue drive."); wait(rid="savedAnswerView", timeout=15)
check("saved_before_the_update_opens_whole", has(contains="4 TB") and has(rid="savedStillRight")); screenshot(f"{OUT}/n0010-still.png")
tap(rid="savedStillRight"); check("says_the_next_day", seen(contains="Checked. Due again on ") and has(text="Undo")); tap(text="Undo"); time.sleep(2); check("undo_brings_it_back", has(contains="Time to check again") and has(rid="savedStillRight"))
tap(rid="savedStillRight"); time.sleep(3); shell(f"am force-stop {PKG}"); launch(); to_list(); open_saved(); wait(rid="collected", timeout=15); tap(rid="savedTab-Answers"); time.sleep(1.5)
check("still_checked_after_a_restart", has(contains="Backup is on the blue drive.") and not has(contains="Time to check again"))
shell(f"su 0 date @{int(shell('date +%s')) - 2 * 86400}"); shell("settings put global auto_time 1")

check("no_crash", app_crashes() == 0)
print(f"{sum(res)}/{len(res)} passed")
