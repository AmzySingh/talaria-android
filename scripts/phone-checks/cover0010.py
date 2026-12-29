#!/usr/bin/env python3
"""App lock on: the card in the list of recent apps shows nothing of the app, also going straight there, and straight back all is as it was.

That card is the running app itself, drawn small, and Android's own screenshot refuses a secure window: the pictures here are the emulator's,
what an eye would see (outside()). First the release before, if it is older than 0.0.10: there the chat MUST be on the card, or the rest would
prove nothing. Then the new version: a chat with half a message and the keyboard, a sent picture looked at closely, a sheet, a menu; by the
button and by the swipe, also on a busy phone with the finger held long; and what must not be covered: the shade, the volume, the phone's own
question, a turn, another app side by side. Each way to the list is filmed, the first try counts, and from the first wing on every picture of the
film must show the wing on an empty card (or no card at all). What the film shows before that is printed (BEFORE).

Usage: cover0010.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
"""
import collections
import glob
import os
import re
import shutil
import struct
import subprocess
import sys
import time
import zlib

import drive
import notices1123 as nt
import notify132 as switches
import quick1120 as q
from drive import adb, add_first_agent, app_crashes, bounds, center, find, has, nodes, open_app_settings, screen_text, shell, tap, type_text, wait
from quick1120 import OUT, PIN, PKG, check, cmd, launch, to_list

CHAT = "Disk space on ci-1"
SDK = int(shell("getprop ro.build.version.sdk"))
TOP, LOW = (.2, .2, .8, .4), (.2, .56, .8, .78)  # the card above the wing, and below it (the keyboard too): of the screen, left, top, right, bottom


def until(f, s=20, every=0.4):
    end = time.time() + s
    while True:
        try: v = f()
        except (RuntimeError, AttributeError, TypeError, IndexError): v = None
        if v not in (None, False, []) or time.time() > end: return v
        time.sleep(every)


def pil():
    try: from PIL import Image
    except ImportError:
        subprocess.run("sudo -n apt-get update -qq; sudo -n apt-get install -yq --no-install-recommends python3-pil", shell=True, capture_output=True)
        from PIL import Image
    return Image


def ffmpeg():
    if not shutil.which("ffmpeg"): subprocess.run("sudo -n apt-get update -qq; sudo -n apt-get install -yq --no-install-recommends ffmpeg", shell=True, capture_output=True)
    return shutil.which("ffmpeg") or "ffmpeg"


def outside(name):
    """What the emulator itself shows, small."""
    d = f"{OUT}/shot"; subprocess.run(["rm", "-rf", d]); os.makedirs(d); path = f"{OUT}/c0010-{name}.png"
    said = subprocess.run([drive.ADB, "emu", "screenrecord", "screenshot", d], capture_output=True, text=True)
    f = until(lambda: glob.glob(d + "/*"), 10, 0.1)
    if not f: raise RuntimeError(f"no picture from the emulator: {said.stdout[:200]} {said.stderr[:200]}")
    time.sleep(1); im = pil().open(f[0]).convert("RGB"); im = im.resize((360, 360 * im.height // im.width)); im.save(path); return im


def content(im, part):
    """How much of that part of the screen isn't its one colour, in percent: 0 for a card with nothing on it."""
    w, h = im.size; p = im.load(); seen = [p[x, y] for y in range(int(part[1] * h), int(part[3] * h)) for x in range(int(part[0] * w), int(part[2] * w))]
    paper = collections.Counter(seen).most_common(1)[0][0]
    return round(100 * sum(max(abs(a - b) for a, b in zip(c, paper)) > 12 for c in seen) / len(seen), 1)


WING = 37 / 360  # its width on a full screen, of the screen's


def wing(im, part=(.36, .3, .64, .7)):
    """Where the folded wing is, in the middle of the card; None without one. Also a darker one, or one on its side."""
    w, h = im.size; p = im.load(); hit = [(x, y) for y in range(int(part[1] * h), int(part[3] * h)) for x in range(int(part[0] * w), int(part[2] * w)) for r, g, b in [p[x, y]] if r > 40 and b < r * .45 and r * .45 < g < r * .8]
    if len(hit) < 30: return None
    xs, ys, k = sorted(x for x, _ in hit), sorted(y for _, y in hit), len(hit) // 50; at = xs[k], ys[k], xs[-1 - k] + 1, ys[-1 - k] + 1
    return at if at[2] - at[0] < w * WING * 1.15 and .5 < (at[2] - at[0]) / (at[3] - at[1]) < 1.9 else None


def beside_the_wing(im, keys=False):
    """What is on the card beside its wing, in percent of the card; None without a wing. The wing's size says how large the card is.
    With keys only above the keyboard, as long as the app is hardly smaller than the screen."""
    from PIL import ImageChops
    at = wing(im)
    if not at: return None
    w, h = im.size; big = (at[2] - at[0]) / w / WING; x, y = (at[0] + at[2]) / 2, (at[1] + at[3]) / 2
    box = max(0, int(x - .44 * w * big)), max(0, int(y - .42 * h * big)), min(w, int(x + .44 * w * big)), min(h, int(y + .42 * h * big))  # not its round corners
    if keys and big > .9: box = *box[:3], int(y + .125 * h * big)
    part = im.crop(box); paper = max(part.getcolors(part.width * part.height))[1]; part.paste(paper, (at[0] - 4 - box[0], at[1] - 4 - box[1], at[2] + 4 - box[0], at[3] + 4 - box[1]))
    r, g, b = ImageChops.difference(part, pil().new("RGB", part.size, paper)).split()
    return round(100 * sum(ImageChops.lighter(ImageChops.lighter(r, g), b).histogram()[25:]) / (part.width * part.height), 2)


def no_app(im, paper):
    """Nothing of the app is seen: not its background, not the picture. Android's list may be without a card for a moment."""
    n = sum(max(abs(a - b) for a, b in zip(c, k)) < 10 for c in im.resize((90, 200)).getdata() for k in (paper, (220, 30, 30), (30, 60, 220)))
    return n < 90


def differs(a, b):
    """In percent, without the clock's line at the top."""
    if a.size != b.size: return 100
    w, h = a.size; pa, pb = a.load(), b.load(); n = d = 0
    for y in range(h // 20, h):
        for x in range(w): n += 1; d += max(abs(i - j) for i, j in zip(pa[x, y], pb[x, y])) > 40
    return round(100 * d / n, 2)


def size(): return tuple(map(int, re.findall(r"(\d+)x(\d+)", shell("wm size"))[-1]))
def in_front(): return (re.findall(r"topResumedActivity=.*? u0 (\S+?)/", shell("dumpsys activity activities")) or [""])[0]
def list_is_there(): return "launcher" in in_front()
def keyboard(): return "mInputShown=true" in shell("dumpsys input_method")


def button(): shell("input keyevent KEYCODE_APP_SWITCH")


def swipe(hold=1.5):
    """Up from the lower edge, and held."""
    w, h = size(); x = w // 2; way = [h - 10 - (h // 2 - 100) * i // 6 for i in range(1, 7)]
    shell(f"input motionevent DOWN {x} {h - 5}; " + "; ".join(f"input motionevent MOVE {x} {y}" for y in way) + f"; sleep {hold}; input motionevent MOVE {x} {way[-1] - 2}; sleep 1; input motionevent UP {x} {way[-1] - 2}")


def slow_swipe():
    """The same on a busy phone, the finger held for 4 s: the app may lose the focus only seconds after Android's word."""
    busy = subprocess.Popen([drive.ADB, "shell", "for i in 1 2 3 4 5 6 7 8; do timeout 9 sh -c 'while :; do :; done' & done; wait"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    time.sleep(1); swipe(4); busy.wait()


def to_the_list(way):
    way(); time.sleep(1); return bool(until(list_is_there, 8))


def filmed(name, f):
    """What f says, and every picture of the film of it that differs from the one before: (second, picture)."""
    path = f"{os.path.abspath(OUT)}/{name}.webm"; adb("emu", "screenrecord", "start", "--time-limit", "40", path, check=False); time.sleep(1.5)
    try: said = f()
    finally: adb("emu", "screenrecord", "stop", check=False); time.sleep(2)
    raw = subprocess.run([ffmpeg(), "-loglevel", "error", "-i", path, "-vf", "fps=30,scale=360:-2", "-f", "image2pipe", "-vcodec", "ppm", "-"], capture_output=True).stdout
    seen, i, n, last = [], 0, 0, None
    while i < len(raw):
        a = raw.index(b"\n", i + 3); w, h = map(int, raw[i + 3:a].split()); a = raw.index(b"\n", a + 1) + 1; one = raw[a:a + w * h * 3]; i = a + w * h * 3
        if one != last: seen.append((round(n / 30, 2), pil().frombytes("RGB", (w, h), one)))
        last = one; n += 1
    return said, seen


def judged(name, seen, keys=False):
    """From the first wing on nothing but the wing, and with keys the keyboard on its way out, before the app gets much smaller. The pictures around the change are kept side by side."""
    on = [(t, beside_the_wing(im)) for t, im in seen]; first = next((k for k, (_, x) in enumerate(on) if x is not None), None)
    if first is None: return False, f"no wing in {len(seen)} pictures"
    small = [im.resize((144, 144 * im.height // im.width)) for _, im in seen[max(0, first - 8):first + 16]]; strip = pil().new("RGB", (12 * 148, 2 * (small[0].height + 4)))
    for k, im in enumerate(small): strip.paste(im, (k % 12 * 148, k // 12 * (im.height + 4)))
    strip.save(f"{OUT}/c0010-{name}-film.png"); print(f"BEFORE {name}: the first wing at {on[first][0]} s, the picture before it at {on[first - 1][0] if first else None} s", flush=True)
    if keys:
        full = [t for t, x in on[first:] if x is not None and x > .3]; on = [(t, beside_the_wing(im, True)) for t, im in seen]
        late = {t for t, x in on[first:] if x is not None and x <= .3} & set(full); print(f"BEFORE {name}: the keyboard still seen, sliding out, in {len(late)} pictures, until {max(late, default=None)} s", flush=True)
    im = seen[first][1]; at = wing(im); paper = im.getpixel(((at[0] + at[2]) // 2, at[1] - 12))
    bad = [(t, x) for (t, x), (_, im) in zip(on[first:], seen[first:]) if (not no_app(im, paper) if x is None else x > .3)]
    return not bad, f"{len(on) - first} pictures from {on[first][0]} to {on[-1][0]} s" + (f", {len(bad)} with something else (second, percent; None is no wing): {bad[:3]} to {bad[-1]}" if bad else "")


def card(name, way):
    """Straight to the list: how much is on the card above and below its middle, and whether the wing is there."""
    if not to_the_list(way): return 100, False
    time.sleep(1); im = outside(name); return max(content(im, part) for part in (TOP, LOW)), bool(wing(im))


def tap_the_card():
    """Whether it opens the app."""
    w, h = size(); shell(f"input tap {w // 2} {h * 45 // 100}"); came = until(lambda: in_front() == PKG, 8); time.sleep(2.5); return bool(came)


def back_by_the_card(name):
    came = tap_the_card(); check(f"{name}_the_card_opens_it", came)
    if not came: unlocked()


def straight(name, there, ways=(("button", button), ("swipe", swipe)), back=True):
    """By the button and by the swipe: an empty card with the wing, on every picture of the film, and back exactly what was open."""
    for how, way in ways:
        was = outside(f"{name}-{how}-open"); keys = keyboard()
        check(f"{name}_{how}_the_open_screen_has_something", content(was, TOP) > 5 and there(), content(was, TOP))
        came, film = filmed(f"{name}-{how}", lambda: (to_the_list(way), time.sleep(2))[0]); check(f"{name}_{how}_the_list_came_the_first_time", came)
        check(f"{name}_{how}_only_the_wing_in_the_film", *judged(f"{name}-{how}", film, keys))
        im = outside(f"{name}-{how}"); got = max(content(im, part) for part in (TOP, LOW)); check(f"{name}_{how}_nothing_on_the_card", got == 0 and wing(im), f"{got} %, the wing at {wing(im)}")
        back_by_the_card(f"{name}_{how}")
        if not back: continue  # a swipe's first touch, beside it, closes a menu
        now = outside(f"{name}-{how}-back")
        check(f"{name}_{how}_back_as_it_was", there() and differs(was, now) < 1 and keyboard() == keys, f"{differs(was, now)} % differs, the keyboard {keys} and {keyboard()}, {screen_text()[:6]}")


def red_picture(path, w=1200, h=900):
    def chunk(t, b): return struct.pack(">I", len(b)) + t + b + struct.pack(">I", zlib.crc32(t + b) & 0xFFFFFFFF)
    line = b"\x00" + bytes((220, 30, 30)) * (w // 2) + bytes((30, 60, 220)) * (w - w // 2)
    with open(path, "wb") as f:
        f.write(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(line * h, 9)) + chunk(b"IEND", b""))


def send_a_picture():
    """Shared from the phone into the chat, and sent."""
    red_picture("red.png"); adb("push", "red.png", "/sdcard/Download/red.png"); shell("content call --uri content://media --method scan_file --arg /sdcard/Download/red.png")
    i = until(lambda: re.findall(r"_id=(\d+), _display_name=red.png", shell("content query --uri content://media/external/file --projection _id:_display_name")), 15)[-1]
    u = f"content://media/external/file/{i}"
    shell(f"am start -a android.intent.action.SEND -d {u} -t image/png --eu android.intent.extra.STREAM {u} --grant-read-uri-permission -n {PKG}/app.talaria.MainActivity")
    until(lambda: has(text="Share with"), 30); x, y = center(until(lambda: find(text=CHAT), 15)); shell(f"input tap {x} {y}")
    if until(lambda: has(text="OK"), 15): tap(text="OK")
    wait(rid="attached", timeout=40); q.hide_keyboard(); n = q.runs(); tap(rid="send"); until(lambda: q.runs() > n, 40); cmd("finish Seen."); wait(text="Seen.", timeout=40)


def unlocked():
    """In front and unlocked, wherever it was."""
    shell(f"am start -n {PKG}/app.talaria.MainActivity"); time.sleep(3)
    for _ in range(4):
        if has(contains="Unlock Talaria") or has(contains="PIN"): shell(f"input text {PIN}"); shell("input keyevent KEYCODE_ENTER")
        elif has(rid="unlock"): tap(rid="unlock")
        else: return
        time.sleep(3)


def open_chat():
    unlocked()
    if not (has(rid="composer") and has(text=CHAT)): to_list(); tap(text=CHAT)
    wait(rid="composer", timeout=20); q.hide_keyboard()


def before():
    """The release before: the chat is on the card. Not from 0.0.10 on."""
    code = int(re.search(r"versionCode=(\d+)", shell(f"dumpsys package {PKG}")).group(1))
    if code >= 80: print("the release before covers its card too", flush=True); return
    open_chat(); got, winged = card("old", button); check("the_release_before_shows_the_chat_there", 5 < got < 100 and not winged, f"{got} %"); back_by_the_card("old")


def not_covered():
    """What isn't the list of recent apps: the app stays as it is, there and afterwards."""
    open_chat(); was = outside("rest")
    def steady(name, go, undo=lambda: None, seen=TOP, s=2.0):
        go(); time.sleep(s); im = outside(name)
        if seen: check(f"{name}_the_app_is_seen", content(im, seen) > 5, f"{content(im, seen)} %")
        undo(); time.sleep(2.5); check(f"{name}_afterwards_as_before", differs(was, outside(name + "-after")) < 1, screen_text()[:6])
    steady("shade", lambda: shell("cmd statusbar expand-notifications"), lambda: shell("cmd statusbar collapse"), seen=None)
    steady("quick-settings", lambda: shell("cmd statusbar expand-settings"), lambda: shell("cmd statusbar collapse"), seen=None)
    steady("volume", lambda: shell("input keyevent KEYCODE_VOLUME_UP"), lambda: time.sleep(3), s=0.5)
    steady("keyboard", lambda: tap(rid="composer"), q.hide_keyboard)
    if SDK < 36:  # turning kills the later one in an emulator
        def turn(r): shell("settings put system accelerometer_rotation 0"); shell(f"settings put system user_rotation {r}")
        steady("turned", lambda: turn(1), lambda: turn(0), seen=(.2, .1, .8, .9), s=4)


def sideways():
    """The list with the phone on its side. The last thing: the emulator's Android 14 opens the next app sideways after it, turned back or not."""
    if SDK >= 36: return
    open_chat(); shell("settings put system accelerometer_rotation 0"); shell("settings put system user_rotation 1"); time.sleep(4)
    came = to_the_list(button); time.sleep(1); im = outside("sideways-card"); got = content(im, (.35, .3, .65, .4)); check("sideways_nothing_on_the_card", came and got == 0 and wing(im, (.4, .3, .6, .7)), f"{got} %, the wing at {wing(im, (.4, .3, .6, .7))}")


def side_by_side():
    """Android 14: another app under it. Readable while the other one is used, and empty on the card. Back while the other one is used, Android
    tells the app nothing: the wing may stay there (a known limit, printed as SEEN) until the first touch."""
    if SDK >= 36: return
    half, there = (.1, .06, .9, .45), (.3, .1, .7, .45); open_chat()
    shell("am start -a android.settings.SETTINGS"); time.sleep(3); shell(f"am start -n {PKG}/app.talaria.MainActivity"); time.sleep(3); unlocked()
    task = lambda app: re.search(r"Task\{\S+ #(\d+) [^\n]*" + re.escape(app) + r"[^\n]*", shell("dumpsys activity activities"))
    def beside():
        shell(f"dumpsys activity service SystemUIService WMShell splitscreen moveToSideStage {task('com.android.settings').group(1)} 1"); time.sleep(4); shell(f"input tap {w // 2} {h - 200}"); time.sleep(2)
    def pair(name):
        """Both still side by side? The emulator lets the pair fall apart now and then."""
        im = outside(name); mine = task(PKG).group(0); both = "visible=true" in mine and "mode=multi-window" in mine
        print(f"SEEN {name}: {'the other app alone' if not both else 'only the wing' if wing(im, there) else str(content(im, half)) + ' % of it'}, in front {in_front()}", flush=True); return both
    w, h = size()
    try:
        beside(); got = content(outside("split"), half); check("split_readable_while_the_other_is_used", got > 5, f"{got} %")
        came = to_the_list(button); time.sleep(1); im = outside("split-card"); got, theirs = content(im, (.2, .19, .8, .3)), content(im, (.2, .55, .8, .8))
        check("split_nothing_on_the_card", came and got == 0 and theirs > 1, f"{got} %, the other app's half {theirs} %")
        shell(f"input tap {w // 2} {h * 45 // 100}"); time.sleep(4); back = pair("split-by-the-card")
        for _ in range(3):
            if back: break
            unlocked(); beside(); to_the_list(button); time.sleep(1); button(); time.sleep(4); back = pair("split-by-the-button")
        shell(f"input tap {w // 2} {h * 20 // 100}"); time.sleep(2); got = content(outside("split-touched"), half)
        check("split_a_touch_brings_it_back", back and got > 5 and in_front() == PKG, f"{got} %, in front {in_front()}")
    finally: shell("am force-stop com.android.settings"); shell("input keyevent KEYCODE_HOME"); time.sleep(3)


def main():
    q.FIFO, q.LOG, old, new = sys.argv[1:5]; switches.FIFO, switches.LOG = q.FIFO, q.LOG
    adb("uninstall", PKG, check=False); adb("install", old); launch(); add_first_agent(); wait(rid="newChat", timeout=30)
    try:
        send_a_picture(); shell(f"locksettings set-pin {PIN}"); check("app_lock_on", nt.app_lock(True)); before()
        adb("install", "-r", new); open_chat()
        to_the_list(button); shell("input keyevent KEYCODE_HOME"); time.sleep(3); open_chat()  # Android 14's list opens beside the card once after an update
        tap(rid="composer"); type_text("half a message"); time.sleep(1)
        straight("chat", lambda: has(text="half a message")); q.hide_keyboard()
        tap(rid="picture"); wait(rid="pictureFull"); x1, y1, x2, y2 = bounds(find(rid="pictureWhole")); x, y = (x1 + x2) // 2, (y1 + y2) // 2
        shell(f"input tap {x} {y} & sleep 0.12; input tap {x} {y}"); time.sleep(1.5)
        straight("picture", lambda: has(rid="pictureFull"), (("button", button), ("swipe", swipe), ("slow", slow_swipe))); shell("input keyevent KEYCODE_BACK"); time.sleep(1.5)
        tap(rid="picker"); time.sleep(3); straight("sheet", lambda: has(text="Model for this chat")); shell("input keyevent KEYCODE_BACK"); time.sleep(1.5)
        to_list(); tap(rid="listMenu"); wait(text="App settings"); straight("menu", lambda: has(text="App settings"), (("button", button),)); straight("menu", lambda: has(text="App settings"), (("swipe", swipe),), back=False)
        to_list(); tap(rid="listMenu"); wait(text="App settings"); straight("menu", lambda: has(text="App settings"), (("slow", slow_swipe),), back=False)

        open_chat(); shell("input keyevent KEYCODE_HOME"); time.sleep(4); got, _ = card("after-home", button); check("after_home_nothing_on_the_card", got == 0, f"{got} %"); unlocked()
        to_list(); open_app_settings(); tap(rid="lockAfter-0"); time.sleep(1); open_chat(); to_the_list(button); time.sleep(2); back_by_the_card("at_once")
        check("at_once_straight_back_is_not_away", has(rid="composer"), screen_text()[:6])
        to_the_list(button); shell("input keyevent KEYCODE_HOME"); time.sleep(4); shell(f"am start -n {PKG}/app.talaria.MainActivity"); time.sleep(4)
        check("at_once_really_away_locks", not has(rid="composer"), screen_text()[:6]); unlocked(); check("and_opens_on_the_chat", bool(until(lambda: has(rid="composer"), 10)))
        to_list(); open_app_settings(); tap(rid="lockAfter-300"); time.sleep(2)
        if has(contains="Confirm it's you") or has(contains="PIN"): shell(f"input text {PIN}"); shell("input keyevent KEYCODE_ENTER"); time.sleep(3)  # a longer wait is asked about

        not_covered(); side_by_side()
        # The phone's own question over the app's settings, as at unlocking
        to_list() if in_front() == PKG else unlocked(); to_list(); open_app_settings(); wait(rid="appLockSwitch"); was = outside("question-before"); tap(rid="appLockSwitch"); time.sleep(3); outside("question")
        shell("input keyevent KEYCODE_BACK"); time.sleep(1.5)
        if not has(rid="appLockSwitch"): shell("input keyevent KEYCODE_BACK"); time.sleep(1.5)
        check("the_phones_question_afterwards_as_before", differs(was, outside("question-after")) < 1, screen_text()[:6])
        check("app_lock_off", nt.app_lock(False)); open_chat(); got, winged = card("lock-off", button); check("lock_off_the_card_shows_the_chat", 5 < got < 100 and not winged, f"{got} %"); back_by_the_card("lock_off")
        check("app_lock_on_again", nt.app_lock(True)); sideways()
    finally:
        adb("shell", f"locksettings clear --old {PIN}", check=False)
        if SDK < 36: shell("settings put system user_rotation 0")
    check("no_crash", app_crashes() == 0)
    print(f"{sum(q.res)}/{len(q.res)} passed")
    return 0 if all(q.res) else 1


if __name__ == "__main__":
    sys.exit(main())
