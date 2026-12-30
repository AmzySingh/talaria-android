#!/usr/bin/env python3
"""Attachments, on the emulator: pictures, PDFs and text files, shared and from the camera, kept, sent once, and what is refused."""
import datetime
import re
import os
import sys
import time

from drive import app_crashes, adb, clear_field, find, has, screenshot, shell, tap, type_text, wait, add_first_agent, open_app_settings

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


DIR = os.environ["FILES"]  # made by make_files.py
TYPES = {"pdf": "application/pdf", "txt": "text/plain", "png": "image/png", "docx": "application/vnd.openxmlformats-officedocument.wordprocessingml.document"}
ids = {}


def put(name):
    adb("push", f"{DIR}/{name}", f"/sdcard/Download/{name}")
    shell(f"content call --uri content://media --method scan_file --arg /sdcard/Download/{name}"); time.sleep(1.5)
    out = shell("content query --uri content://media/external/file --projection _id:_display_name")
    ids[name] = re.findall(rf"_id=(\d+), _display_name={re.escape(name)}", out)[-1]


def share(name, t=None):
    if name not in ids: put(name)
    u = f"content://media/external/file/{ids[name]}"
    shell(f"am start -a android.intent.action.SEND -d {u} -t {t or TYPES[name.split('.')[-1]]} --eu android.intent.extra.STREAM {u} --grant-read-uri-permission -n {PKG}/app.talaria.MainActivity")
    time.sleep(4)


def choose():
    tap(text="Local"); time.sleep(1)
    if has(text="Add it"): tap(text="Add it")
    time.sleep(6); hide_keyboard()


def comes(text):
    """The file's name comes a moment after the sheet."""
    try: return wait(text=text, timeout=30) is not None
    except TimeoutError: return False


def pictures():
    l = [x for x in open(LOG).read().splitlines() if x.startswith("RUN ")]
    return re.findall(r"PICTURES (\d+) LIST (\w+) BYTES (\d+)", l[-1])[0] if l else None


def disk(d):
    """How many files the app has there (the emulator's own root)."""
    return len([x for x in shell(f"su 0 sh -c 'ls /data/data/{PKG}/{d} 2>/dev/null'").split() if x])


def ok():
    if has(text="OK"): tap(text="OK"); time.sleep(1)


def clear():
    for _ in range(12):
        if not has(contains="Remove "): return
        tap(contains="Remove "); time.sleep(0.4)


def home():
    shell("input keyevent KEYCODE_HOME"); time.sleep(3)


def back():
    shell("input keyevent KEYCODE_BACK"); time.sleep(2)


def locked():
    """(whether it asks to unlock, and showed nothing of what was shared up to then, what was seen)"""
    seen, end = [], time.time() + 20
    while time.time() < end:
        now = [t for t in __import__("drive").screen_text() if t]; seen += now
        if any("Unlock Talaria" in t or "Talaria is locked" in t for t in now):
            return not any(w in t for t in seen for w in ("photo.png", "1 file", "Share with", "Use in")), seen[-12:]
        time.sleep(1)
    return False, seen[-12:]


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


launch(); wait(rid="newChat", timeout=30)
check("agent_and_key_kept", not has(contains="rejected"))
# ---- a picture ----
share("photo.png"); check("sheet_says_file", comes("photo.png")); choose(); check("note_about_memory", has(contains="may remember what you attach")); ok()
check("chip", has(contains="photo.png")); screenshot(f"{OUT}/attach-chip.png")
hide_keyboard(); tap(rid="composer"); type_text("look"); hide_keyboard()
home(); shell(f"am kill {PKG}"); time.sleep(2); shell(f"monkey -p {PKG} -c android.intent.category.LAUNCHER 1"); time.sleep(8); to_list(); tap(rid="newChat"); wait(rid="composer", timeout=15); hide_keyboard(); time.sleep(2)
check("chip_survives_process_death", has(contains="photo.png") and "look" in (find(rid="composer").get("text") or ""))
check("bytes_on_disk_before", disk("no_backup/attached") == 1, disk("no_backup/attached")); check("encrypted", "JFIF" not in shell(f"su 0 sh -c 'head -c 400 /data/data/{PKG}/no_backup/attached/*'"))
tap(rid="send"); time.sleep(8); p = pictures(); check("sent_one_picture_as_a_list", p and p[0] == "1" and p[1] == "true", p); check("shrunk", p and int(p[2]) <= 290000)
check("nothing_left_on_disk", disk("no_backup/attached") == 0, disk("no_backup/attached"))
fake("finish I can't say what I saw."); wait(contains="I can't say", timeout=30); time.sleep(2)
check("shown_as_its_picture", has(rid="picture") and not has(contains="[1 picture") and not has(contains="/srv/")); screenshot(f"{OUT}/attach-sent.png")
# ---- PDFs ----
to_list(); check("no_server_path_in_the_list", not has(contains="/srv/")); tap(rid="newChat"); time.sleep(2); check("no_server_path_in_a_new_chat", not has(contains="/srv/")); to_list(); share("three.pdf"); choose(); time.sleep(4); check("three_pages", has(contains="three.pdf") and has(contains="3 pages"), __import__("drive").screen_text()[-12:]); screenshot(f"{OUT}/attach-pdf.png")
tap(rid="send"); time.sleep(8); p = pictures(); check("three_pictures", p and p[0] == "3", p); fake("finish Read."); time.sleep(6)
def choose_long():
    tap(text="Local"); time.sleep(1)
    if has(text="Add it"): tap(text="Add it")
    wait(contains="has 12 pages", timeout=40)


to_list(); share("twelve.pdf"); choose_long(); back(); time.sleep(3); check("back_is_an_answer", not has(contains="has 12 pages"))
to_list(); share("twelve.pdf"); choose_long(); check("asks_which_pages", True); screenshot(f"{OUT}/attach-pages.png")
check("pages_are_choices", all(has(text=t) for t in ("1 to 5", "6 to 10", "8 to 12", "Other pages…")) and not has(text="TO"), __import__("drive").screen_text()[-12:])
tap(text="8 to 12"); tap(text="Attach"); time.sleep(8); hide_keyboard(); check("one_chip_for_the_file", has(contains="Pages 8 to 12 of 12"), __import__("drive").screen_text()[-12:])
tap(contains="Pages 8 to 12 of 12"); wait(contains="These 5 of its 12 pages go with your message.", timeout=20); time.sleep(2); screenshot(f"{OUT}/attach-pages-sheet.png"); tap(contains="Remove page 9"); time.sleep(2)
check("a_page_taken_off_is_said", has(contains="These 4 of its 12 pages go with your message."), __import__("drive").screen_text()[-12:]); back(); time.sleep(2); check("and_on_the_chip", has(contains="Pages 8, 10, 11, 12 of 12"), __import__("drive").screen_text()[-12:]); tap(rid="send"); time.sleep(8); p = pictures(); check("four_pictures", p and p[0] == "4", p); fake("finish Read."); time.sleep(6)
# ---- refused ----
for name, words in [("locked.pdf", "protected with a password"), ("broken.pdf", "damaged"), ("bin.txt", "can't be sent yet"), ("doc.docx", "is damaged, or only a part of it"), ("long.txt", "too long"), ("bomb.png", "too many pixels")]:
    to_list(); share(name); choose(); time.sleep(2); t = " ".join(x for x in __import__("drive").screen_text() if x); check("refused_" + name, words in t, t[-160:]); ok()
check("alive", shell(f"pidof {PKG}").strip() != "")
# ---- a text file ----
to_list(); share("notes.txt"); choose(); check("text_chip", has(contains="notes.txt")); n = runs(); tap(rid="composer"); type_text("read"); hide_keyboard(); tap(rid="send"); time.sleep(8)
check("file_sent_as_a_list", runs() == n + 1 and pictures()[1] == "true", pictures()); check("contents_not_in_the_bubble", has(contains="[notes.txt]") and not has(contains="line three"))
fake("finish Fine."); time.sleep(6)
# ---- a running task, no network, taken back ----
to_list(); tap(rid="newChat"); wait(rid="composer", timeout=15); shell("cmd connectivity airplane-mode enable"); time.sleep(5); share("photo.png"); choose(); tap(rid="composer"); type_text("later"); hide_keyboard(); tap(rid="send"); wait(rid="takeBack", timeout=60); n = runs()
check("failed_keeps_it", has(rid="picture")); shell(f"am force-stop {PKG}"); shell("cmd connectivity airplane-mode disable"); time.sleep(12); launch(); wait(rid="newChat", timeout=30); tap(rid="newChat"); wait(rid="takeBack", timeout=20); check("not_sent_by_itself", runs() == n, (runs(), n))
tap(rid="takeBack"); time.sleep(3); check("taken_back_with_its_picture", has(contains="photo.png")); hide_keyboard(); tap(rid="send"); time.sleep(8); check("then_sent_once", runs() == n + 1 and pictures()[0] == "1", pictures()); fake("finish Done."); time.sleep(5)
# ---- + and the camera ----
to_list(); tap(rid="newChat"); wait(rid="composer", timeout=15); hide_keyboard(); tap(contains="Attach"); time.sleep(2); check("plus_menu", has(text="Photos") and has(text="Camera") and has(contains="File (PDF")); screenshot(f"{OUT}/attach-plus.png")
tap(text="Photos"); time.sleep(5); top = shell("dumpsys activity activities | grep -m1 topResumedActivity"); check("photo_picker", PKG not in top, top.strip()); back(); time.sleep(1); back() if PKG not in shell("dumpsys activity activities | grep -m1 topResumedActivity") else None
hide_keyboard(); tap(contains="Attach"); time.sleep(2); tap(text="Camera"); time.sleep(8); top = shell("dumpsys activity activities | grep -m1 topResumedActivity"); check("camera_opens", "camera" in top.lower(), top.strip())
for _ in range(4):
    if has(text="NEXT"): tap(text="NEXT"); time.sleep(2)
    elif has(contains="Deny") or has(contains="Don"): break
shell("input keyevent KEYCODE_CAMERA"); time.sleep(4)
for lab in ("Done", "OK", "Confirm"):
    if has(contains=lab): tap(contains=lab); break
time.sleep(6); check("note_only_once", not has(contains="may remember")); hide_keyboard(); cam = has(contains="photo.jpg"); check("camera_photo_attached", cam, __import__("drive").screen_text()[:10]); screenshot(f"{OUT}/attach-camera.png")
check("no_photo_left_in_the_cache", disk("cache/camera") == 0, disk("cache/camera"))
for _ in range(3):
    if PKG not in shell("dumpsys activity activities | grep -m1 topResumedActivity"): back()
launch(); clear()
# ---- app lock ----
to_list(); shell(f"locksettings set-pin {PIN}"); open_app_settings(); tap(rid="appLockSwitch"); time.sleep(2); shell(f"am force-stop {PKG}"); share("photo.png")
check("locked_shows_nothing", *locked()); unlock(); check("sheet_after_unlock", comes("photo.png")); choose(); check("read_after_unlock", has(contains="photo.png")); clear()
to_list(); open_app_settings(); tap(rid="appLockSwitch"); time.sleep(1); shell(f"locksettings clear --old {PIN}"); to_list()
# ---- small screen, huge text ----
import atexit
atexit.register(lambda: (shell("settings put system font_scale 1.0"), shell("wm density reset")))
shell("settings put system font_scale 2.0"); shell("wm density 540"); time.sleep(3); launch(); time.sleep(4); to_list(); share("photo.png"); choose(); screenshot(f"{OUT}/attach-large.png"); check("large_send_and_chip", has(rid="send") and has(contains="photo.png")); clear()
# "Which pages?" with the keyboard up: Attach has to be reachable, if need be by scrolling. After a fresh install: that is when the box's
# first keyboard covered it. At the end, because the install takes away all that the steps above made.
shell("settings put system font_scale 1.0"); shell("wm density reset"); time.sleep(3)
adb("uninstall", PKG); adb("install", NEW); launch(); add_first_agent(); shell("am force-stop com.google.android.inputmethod.latin")
shell("settings put system font_scale 2.0"); shell("wm density 540"); time.sleep(3); launch(); time.sleep(4)
def reach(**what):
    """Scrolls the box, which is taller than this screen in this text, until it shows."""
    for _ in range(6):
        if has(**what): return
        shell("input swipe 540 1500 540 1100 300"); time.sleep(1.5)
to_list(); share("twelve.pdf"); choose_long(); reach(text="Other pages…"); tap(text="Other pages…"); time.sleep(1); reach(text="5"); tap(text="5"); time.sleep(2); up = "mInputShown=true" in shell("dumpsys input_method")
check("keyboard_up", up); screenshot(f"{OUT}/attach-pages-keyboard.png")
# A dialog's window has no test names: by its words. Reachable means a tap on it works with the keyboard up, if need be after scrolling.
# Android's list of words tells a button's whole size even when only its edge shows over the keyboard (Android 16: 38 px of it), and a tap
# on its middle then lands on the keyboard. So it is scrolled, as a finger would, until its middle belongs to the app. The keyboard's height
# differs from one time to the next.
def attach_under_the_finger():
    n = find(text="Attach")
    if n is None: return False
    x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", n.get("bounds"))); who = __import__("drive")._takes_touch((x1 + x2) // 2, (y1 + y2) // 2)
    print(f"Attach at {n.get('bounds')}, a tap there goes to {who}", flush=True)
    return "InputMethod" not in (who or "InputMethod")
for _ in range(5):
    if attach_under_the_finger(): break
    shell("input swipe 540 900 540 500 300"); time.sleep(1.5)
was = time.time(); tap(text="Attach"); noted = False
while time.time() - was < 60 and not (noted and has(contains="Pages 1 to 5 of 12")):  # five pages to draw: a slow phone needs more than 8 s
    if has(text="OK"): ok(); noted = True  # the note about memory comes again after an install, over the pages
    else: time.sleep(1)
print(f"pages there after {time.time() - was:.0f} s", flush=True)
check("attach_reachable_with_the_keyboard_up", has(contains="Pages 1 to 5 of 12"), __import__("drive").screen_text()[:12]); hide_keyboard()
to_list()
shell("settings put system font_scale 1.0"); shell("wm density reset")
check("no_crash", app_crashes() == 0)
print(f"{sum(res)}/{len(res)} passed")
