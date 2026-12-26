#!/usr/bin/env python3
"""Colours: update over the previous version on a light and on a dark phone, choose, restart, no flash, lock.

Usage: colours17.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
"No flash" looks at a recording of the start, frame by frame: needs ffmpeg here. Android 12+.
"""
import os
import shutil
import subprocess
import sys
import tempfile
import time

from drive import ADB, adb, clear_field, find, has, shell, tap, type_text, wait, add_first_agent, open_app_settings

OLD, NEW = sys.argv[-2:]
PKG = "app.talaria.staging"
PIN = "1111"
OUT = os.environ.get("OUT", ".")
LIGHT = ("Marble", "Daylight")
BG = {"Night Gold": "07070d", "Obsidian": "000000", "Graphite": "121212", "Ember": "110c0a", "Aegean": "07101d", "Laurel": "07100c", "Amethyst": "0d0914", "Lilac": "121212", "Marble": "faf7f1", "Daylight": "f5f8fc"}
res = []


def check(n, ok, d=""):
    res.append(bool(ok))
    print(("PASS " if ok else "FAIL ") + n + (" - " + str(d)[:200] if d else ""), flush=True)


def night(on):
    shell(f"cmd uimode night {'yes' if on else 'no'}")
    time.sleep(2)


def launch():
    for _ in range(12):
        shell(f"am start -n {PKG}/app.talaria.MainActivity")
        time.sleep(4)
        if has(text="Wait"):
            tap(text="Wait")
            time.sleep(3)
        if has(rid="firstRunStart") or has(rid="newChat") or has(rid="unlock") or has(contains="Unlock Talaria") or has(contains="PIN"):
            return


def stop():
    shell("input keyevent KEYCODE_HOME")
    time.sleep(1)
    shell(f"am force-stop {PKG}")
    time.sleep(1)


def pixels(raw, w, x=4):
    """A corner of the app's own background, above the keyboard and away from any words: the left edge, half way down."""
    h = len(raw) // (w * 3)
    i = ((h // 2) * w + x) * 3
    return raw[i:i + 3]


def shown():
    with tempfile.NamedTemporaryFile(suffix=".png") as f:
        f.write(subprocess.run([ADB, "exec-out", "screencap", "-p"], capture_output=True).stdout)
        f.flush()
        raw = subprocess.run(["ffmpeg", "-v", "error", "-i", f.name, "-vf", "scale=270:-2", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"], capture_output=True).stdout
    return pixels(raw, 270)


def near(px, name, slack=10):
    want = bytes.fromhex(BG[name])
    return len(px) == 3 and all(abs(a - b) <= slack for a, b in zip(px, want))


def settings():
    for _ in range(6):
        if has(rid="newChat"):
            break
        shell("input keyevent KEYCODE_BACK")
        time.sleep(0.8)
    open_app_settings()


def reach(**what):
    for _ in range(8):
        if has(**what):
            return
        shell("input swipe 500 1500 500 900 300")
        time.sleep(0.8)


def chosen(t):
    n = find(rid=t)
    return n is not None and (n.get("selected") == "true" or n.get("checked") == "true")


def choose(*tags):
    settings()
    tap(rid="colours")
    time.sleep(1)
    for t in tags:
        for _ in range(4):
            shell("input swipe 500 700 500 1700 200")
        reach(rid=t)
        # A tap can come before the screen takes it: tap again until it shows as chosen (it's the choosing that is tested).
        for _ in range(4):
            tap(rid=t)
            end = time.time() + 3
            while time.time() < end and not chosen(t):
                time.sleep(0.4)
            if chosen(t):
                break
        check(f"chosen {t}", chosen(t))


MIN_FRAMES = 15


# Until the app has read whether its lock is on, it keeps itself out of every picture and recording: the recorder writes black for it, seen
# through the start picture as that fades. Android 16 can record the app all the same, as root: there every frame counts. Android 14 can't.
SEES_ALL = int(shell("getprop ro.build.version.sdk")) >= 36


def hidden(frame, w, look):
    """Nothing but [look]'s own colour with more or less black behind it, dark where a look is told from another: the app hidden from the
    recording while the start picture goes, bottom last. A person sees the look's plain background then."""
    h = len(frame) // (w * 3); want = bytes.fromhex(BG[look])
    dots = [frame[(y * w + x) * 3:(y * w + x) * 3 + 3] for y in range(h * 8 // 100, h * 94 // 100, 9) for x in range(4, w - 4, 9)
            if max(abs(x - w // 2), abs(y - h // 2)) > w * 22 // 100]  # but for the start picture's mark in the middle
    dimmed = lambda c: all(abs(a - b * max(c) / max(want)) <= 8 for a, b in zip(c, want))
    return max(pixels(frame, w)) < 0.9 * max(want) and all(map(dimmed, dots))


def start_without_flash(name, look, forbidden):
    """Every frame of a cold start: home screen, then only the look's own background. [forbidden] looks never show."""
    stop()
    at = "/data/local/tmp/c17.mp4"
    rec = subprocess.Popen([ADB, "shell", f"su 0 screenrecord --capture-secure --time-limit 8 {at}; su 0 chmod 644 {at}" if SEES_ALL else f"screenrecord --time-limit 8 {at}"])
    time.sleep(1.5)
    shell(f"am start -n {PKG}/app.talaria.MainActivity")
    rec.wait()
    with tempfile.TemporaryDirectory() as d:
        adb("pull", at, f"{d}/v.mp4"); shell(f"su 0 rm {at}"); shutil.copy(f"{d}/v.mp4", f"{OUT}/c17-{name.replace(', ', '-').replace(' ', '-')}.mp4")
        raw = subprocess.run(["ffmpeg", "-v", "error", "-i", f"{d}/v.mp4", "-vf", "scale=270:-2,setsar=1", "-f", "rawvideo", "-pix_fmt", "rgb24", f"{d}/v.raw"], capture_output=True)
        probe = subprocess.run(["ffmpeg", "-i", f"{d}/v.mp4", "-vf", "scale=270:-2", "-vframes", "1", f"{d}/1.ppm"], capture_output=True)
        head = open(f"{d}/1.ppm", "rb").read(20).split() if probe.returncode == 0 else []
        if raw.returncode or len(head) < 3:
            check(name, False, "couldn't read the recording")
            return
        w, h = int(head[1]), int(head[2])
        data = open(f"{d}/v.raw", "rb").read()
    n = w * h * 3
    whole = [data[i:i + n] for i in range(0, len(data) - n + 1, n)]
    black = [not SEES_ALL and look in LIGHT and hidden(f, w, look) for f in whole]; shown_last = max((i for i, b in enumerate(black) if not b), default=-1); frames, inner, begun = [], [], False
    for i, f in enumerate(whole):
        if black[i] and begun and i < shown_last: continue  # only between the look's own first colour and the app
        frames.append(pixels(f, w)); inner.append(pixels(f, w, w // 8)); begun = begun or not black[i] and near(frames[-1], look, 24)
    if len(frames) < len(whole): print(f"NOTE: {name}: {len(whole) - len(frames)} of {len(whole)} frames are dark because the app hid itself from the recording; not judged here, but on Android 16", flush=True)
    if len(frames) < MIN_FRAMES:
        check(name, False, f"the recording kept only {len(frames)} frames")  # nothing can be judged from so few
        return
    print(f"{name}, frame by frame:", " ".join(f"{i}:{f.hex()}" for i, f in enumerate(frames) if i == 0 or f != frames[i - 1]), flush=True)
    # The video's colours are a little off, so near in brightness, and only looks that are far apart are told from each other.
    first = next((i for i, f in enumerate(frames) if near(f, look, 14)), None)
    # The recording's colours drift: then the first frame that is this look's lightness and near enough (wider), never another look's.
    if first is None:
        light_look = sum(bytes.fromhex(BG[look])) > 380
        first = next((i for i, f in enumerate(frames) if near(f, look, 24) and (sum(f) > 380) == light_look and not any(near(f, x, 14) for x in forbidden)), None)
    seen = list(dict.fromkeys(f.hex() for f in frames))  # what the frames showed, in order, for when it fails
    check(name + " starts in its colours", first is not None, look if first is not None else f"{look}; {len(frames)} frames: {' '.join(seen[:12])}")
    if first is not None:
        bad = [i for i, f in enumerate(frames[first:]) if any(near(f, x, 14) for x in forbidden)]
        # Between the home screen (the first frame's colour) and the look's own there is only the window opening: a mixture of the two.
        home = next(i for i in range(first, -1, -1) if i == 0 or all(abs(a - b) <= 6 for a, b in zip(frames[i], frames[0])))
        check(name + ": the home screen isn't like a look that mustn't show", not any(near(frames[0], x, 6) for x in forbidden), frames[0].hex())
        # A window that still grows doesn't reach the edge yet, where the home screen, a little darker, is like a dark look: so further in too.
        early = [f.hex() for f, g in zip(frames[home + 1:first], inner[home + 1:first]) if any(near(f, x, 14) and near(g, x, 14) for x in forbidden)]
        check(name + " shows no other look first", not early, (home, first, early[:5]))
        light = sum(bytes.fromhex(BG[look])) > 380
        flips = [i for i, f in enumerate(frames[first:]) if (sum(f) > 380) != light]
        check(name + " never shows others", not bad and not flips, (bad[:3], flips[:3]))


def unlock():
    if has(rid="unlock"):
        tap(rid="unlock")
        time.sleep(2)
    type_text(PIN)
    shell("input keyevent KEYCODE_ENTER")
    time.sleep(3)


def lock_after(phone, look):
    """The lock was on before the update. It stays on, in the new colours, with nothing behind it."""
    launch()
    check(f"locked after the update, {phone} phone", not has(rid="newChat") and (has(contains="Unlock Talaria") or has(contains="PIN") or has(contains="Talaria is locked")))
    unlock()
    wait(rid="newChat", timeout=20)
    # with the lock on the phone gives no picture of the app, and rightly so
    check(f"no picture while the lock is on, {phone} phone", shown() in (b"", b"\0\0\0"), shown().hex())  # Android 16 gives a black one, and neither look is black


for phone, look, other in (("light", "Marble", "Night Gold"), ("dark", "Night Gold", "Marble")):
    night(phone == "dark")
    adb("shell", f"locksettings clear --old {PIN}", check=False)  # no PIN yet: Android 16 calls that a failure
    adb("uninstall", PKG, check=False)
    adb("install", "-r", OLD)
    shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
    launch()
    add_first_agent()
    shell(f"locksettings set-pin {PIN}")
    settings(); reach(rid="appLockSwitch"); tap(rid="appLockSwitch"); time.sleep(1)
    stop()
    print(adb("install", "-r", NEW).strip().splitlines()[-1])
    v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
    check("updated", os.environ["WANT"] in v, v)
    lock_after(phone, look)

    # the lock off again: the starts below show the app itself
    settings(); reach(rid="appLockSwitch"); n = find(rid="appLockSwitch")
    check("lock setting kept", n.get("checked") == "true"); tap(rid="appLockSwitch"); time.sleep(2)
    unlock()  # turning the lock off asks for the phone's own lock first
    check("lock turned off", find(rid="appLockSwitch").get("checked") == "false")
    shell(f"locksettings clear --old {PIN}")
    time.sleep(2); px = shown(); check(f"{phone} phone shows {look}", near(px, look), px.hex())
    start_without_flash(f"{phone} phone, System", look, [other])

    # on System it follows the phone while open
    launch(); wait(rid="newChat")
    night(phone != "dark"); check("follows the phone while open", near(shown(), other), shown().hex())
    night(phone == "dark"); check("and back", near(shown(), look), shown().hex())

    # the other mode than the phone's, kept through a restart, also by what the phone shows first
    forced = "Daylight" if phone == "dark" else "Aegean"
    choose("mode-Light" if phone == "dark" else "mode-Dark", f"look-{forced}")
    check("applies at once", near(shown(), forced), shown().hex())
    start_without_flash(f"{phone} phone, {forced}", forced, [look])
    wait(rid="newChat", timeout=20)
    check("kept through a restart", near(shown(), forced), shown().hex())

    # each look once: the dark ones on the light phone, the light ones on the dark phone
    looks = [p for p in BG if (p in LIGHT) == (phone == "dark")]
    for p in looks:
        choose("mode-Light" if p in LIGHT else "mode-Dark", f"look-{p}")
        check(f"{p} applies", near(shown(), p, 6), shown().hex())
    stop(); launch(); wait(rid="newChat", timeout=20)
    check("the last one is kept", near(shown(), looks[-1], 6), shown().hex())
    settings(); tap(rid="colours"); time.sleep(1); reach(rid=f"look-{looks[-1]}"); check("and still chosen", chosen(f"look-{looks[-1]}"))  # some have the same background
    stop()

    # an update over itself keeps the choice
    print(adb("install", "-r", NEW).strip().splitlines()[-1])
    launch(); wait(rid="newChat", timeout=20)
    check("kept through an update", near(shown(), looks[-1], 6), shown().hex())

_log = subprocess.run([ADB, "logcat", "-d"], capture_output=True, text=True, errors="replace").stdout.splitlines()
fatal = sum(1 for _i, _l in enumerate(_log) if "FATAL EXCEPTION" in _l and any("app.talaria" in _x for _x in _log[_i:_i + 4]))  # Talaria's own, not another app's
check("no_crash", fatal == 0, fatal)
night(False)
print(f"{sum(res)}/{len(res)} passed")
