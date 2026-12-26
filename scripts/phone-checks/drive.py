#!/usr/bin/env python3
"""Small adb + uiautomator driver for the phone checks on an emulator.

Controls are found by Compose test tag (exposed as resource-id) or by visible text.
Only the fake agent's test key is ever typed here: never a real one.

A phone script (<fifo> <fake.log> ... <apk>) that imports this file gets, without a word of its own:
the phone made ready first (ready()), an exit code that is 0 only when every check passed (_run_and_count()), and, when it stops, whether
that was outside the app (_outside()). A stop is a failure either way: nothing is tried a second time by itself.
"""
import difflib
import glob
import hashlib
import os
import re
import stat
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

ADB = os.path.join(os.environ.get("ANDROID_HOME", "/usr/local/lib/android/sdk"), "platform-tools", "adb")

# FAKE_PORT: another port than 8642 for the fake agent. Which phone: adb's own ANDROID_SERIAL.
FAKE_PORT = int(os.environ.get("FAKE_PORT") or 8642)
FAKE_URL, SECOND_FAKE_URL = (f"http://10.0.2.2:{p}" for p in (FAKE_PORT, FAKE_PORT + 1))


class OutsideApp(RuntimeError):
    """The phone, its network or the fake agent let the script down, not the app."""


LEAVE_PERMISSION_BOX = False  # a script that wants to see Android's own permission box sets drive.LEAVE_PERMISSION_BOX
_root = None                  # the last screen reading
_network_touched = False      # the script itself turned a network off or on: a lost network then proves nothing


def adb(*args, check=True, capture=True):
    global _network_touched
    if args[0] == "shell" and re.search(r"airplane-mode|svc (wifi|data)", args[-1]): _network_touched = True
    r = subprocess.run([ADB, *args], capture_output=capture, text=True, errors="replace")  # a phone log may hold bytes that aren't text
    if check and r.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args[:3])}… failed: {r.stderr.strip()[:200]}")
    if args[0] == "install" and r.returncode == 0: _installed(args[-1])
    return r.stdout


def shell(cmd):
    if re.search(r"user_rotation [13]", cmd) and int(adb("shell", "getprop ro.build.version.sdk")) >= 36:
        raise SystemExit("STOPPED: turning the screen kills Android 16 on this emulator, and it can't start again while that stays set. Use `wm size 2400x1080`.")
    return adb("shell", cmd)


def dump():
    """The screen now. Android's own permission box is answered with Allow first: it would cover whatever the script looks for."""
    global _root
    for _ in range(4):
        _root = _dump()
        allow = None if LEAVE_PERMISSION_BOX else _allow_button(_root)
        if allow is None: break
        print("closed Android's permission box: " + " / ".join(t for t in (n.get("text") for n in _root.iter("node")) if t), flush=True)
        x, y = center(allow); shell(f"input tap {x} {y}"); time.sleep(1.5)
    return _root


def _allow_button(root):
    for n in root.iter("node"):
        if re.search(r"permissioncontroller:id/permission_allow_(foreground_only_)?button$", n.get("resource-id") or ""): return n


def _dump():
    # The old file goes first and is read only after a dump that worked: a failed dump (it does, now and then, on a busy
    # phone) would otherwise hand back an earlier screen as if it were this one.
    # /tmp is memory, and only on newer Androids: a full phone (send151) has no room left for the file elsewhere.
    for _ in range(10):
        out = adb("shell", "for f in /sdcard/ui.xml /tmp/ui.xml; do rm -f $f; uiautomator dump $f >/dev/null 2>&1 && [ -s $f ] && cat $f && break; done", check=False)
        if out.strip().startswith("<?xml") and out.strip().endswith(">"):
            try:
                return ET.fromstring(out.strip())
            except ET.ParseError:
                pass
        time.sleep(1)
    raise RuntimeError("uiautomator dump failed")


def nodes(root=None):
    root = root if root is not None else dump()
    return list(root.iter("node"))


def find(rid=None, text=None, contains=None, root=None):
    for n in nodes(root):
        if rid and n.get("resource-id") == rid:
            return n
        if text and n.get("text") == text:
            return n
        if contains and (contains in (n.get("text") or "") or contains in (n.get("content-desc") or "")):
            return n
    return None


def center(n):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
    return (x1 + x2) // 2, (y1 + y2) // 2


def bounds(n):
    return tuple(map(int, re.findall(r"-?\d+", n.get("bounds"))))


def tap(rid=None, text=None, contains=None, timeout=15):
    """Tap the first match. All of it is brought into sight first, and Android must be ready to pass a touch on."""
    n = in_sight(lambda: find(rid=rid, text=text, contains=contains), wait(rid=rid, text=text, contains=contains, timeout=timeout), rid or text or contains)
    x, y = center(n); until = time.time() + 5
    while "InputMethod" in wait_for_touch(x, y):  # the keyboard, on its way out or here to stay
        if time.time() > until: raise TimeoutError(f"the keyboard covers the middle of {rid or text or contains}: {bounds(n)}")
        time.sleep(0.5); dump(); now = find(rid=rid, text=text, contains=contains, root=_root)
        if now is not None: n = now; x, y = center(n)  # what it covered may move
    shell(f"input tap {x} {y}")
    time.sleep(0.4)


def _cut_off(n, root):
    """(the list around n, "top"/"bottom") when n ends exactly where what can be seen of its list ends, else None. Android only tells the
    part of n that shows, so it may go on beyond that edge. A small thing that only peeps out may even be told as big as a finger, past the edge. The edge is the list's own, or a neighbour's laid over it (the message box)."""
    up = {c: p for p in root.iter() for c in p}
    line = [n]
    while line[-1] in up: line.append(up[line[-1]])
    x1, y1, x2, y2 = bounds(n)
    for s in line[1:]:
        if s.get("scrollable") != "true": continue
        sx1, sy1, sx2, sy2 = bounds(s)
        if "Horizontal" in (s.get("class") or "") or sx2 - sx1 > 3 * (sy2 - sy1): continue  # a row of chips
        inside = set(s.iter())
        others = [bounds(o) for o in root.iter("node") if o not in inside and o not in line]
        others = [o for o in others if o[0] < x2 and o[2] > x1 and o[3] > o[1]]
        low, high = y2 >= sy2 - 2 or any(abs(y2 - o[1]) <= 2 for o in others), y1 <= sy1 + 2 or any(abs(y1 - o[3]) <= 2 for o in others)
        if low != high: return s, "bottom" if low else "top"  # both: it fills the list, nothing to gain
    return None


def in_sight(look, n, name=""):
    """n, all of it on the screen: its list is moved until none of it is cut off. The first move is a small one (too short for pull to
    refresh): when nothing moves, the list ends there and n was whole all along."""
    first = bounds(n)
    for i in range(10):
        cut = _cut_off(n, _root)
        if cut is None:
            if i: print(f"scrolled all of {name} into sight: {first} -> {bounds(n)}", flush=True)
            return n
        s, side = cut; x1, y1, x2, y2 = bounds(s)
        step = min(90 if i == 0 else 300, (y2 - y1) // 4)  # never enough to pull the list down to refresh it
        mid = (y1 + y2) // 2; way = -1 if side == "bottom" else 1
        shell(f"input swipe {(x1 + x2) // 2} {mid - way * step // 2} {(x1 + x2) // 2} {mid + way * step // 2} 500"); time.sleep(0.8)
        before = bounds(n); dump(); n = look()
        if n is None: raise TimeoutError(f"{name} went out of sight while it was scrolled")
        if bounds(n) == before: return n
    raise TimeoutError(f"{name} never came fully into sight: {bounds(n)}")


def _on_panel(x, y, out):
    """x, y as Android's list of windows counts them: on the panel itself, however the phone is turned and whatever size `wm size` gave the
    screen. The list says how the one lies on the other."""
    m = re.search(r"^ *Display: 0\n.*\n *transform \(ROT_\d+\).*\n((?: *-?[\d.]+ +-?[\d.]+ +-?[\d.]+\n){2})", out, re.M)
    if not m: return x, y
    a, b, right, c, d, down = map(float, m.group(1).split())
    x, y, size = x - right, y - down, a * d - b * c
    return (round((d * x - b * y) / size), round((a * y - c * x) / size)) if size else (x, y)


def _takes_touch(x, y):
    """The window Android would give a touch at x, y: the front one there. None: no window, and the touch is dropped."""
    out = adb("shell", "dumpsys input", check=False)
    x, y = _on_panel(x, y, out)
    windows = re.findall(r"^ *\d+: name=(.*?), id=.*?inputConfig=(.*?), alpha=.*?touchableRegion=(\S*?), ownerPid", out.split("Input Dispatcher State", 1)[-1].split("Connections:", 1)[0], re.M)
    if not windows: return "unknown"  # said in other words on this Android: nothing to go by
    for name, how, region in ((n.strip("'"), h, r) for n, h, r in windows):  # Android 14 puts the name in quotes
        if re.search(r"SPY|NOT_TOUCHABLE|NOT_VISIBLE|NO_INPUT_CHANNEL", how): continue
        if any(int(a) <= x < int(c) and int(b) <= y < int(d) for a, b, c, d in re.findall(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", region)): return name
    return None


def _on_screen():
    """The package of the window that was read last. Not a node's own: Talaria's notice in the shade is Talaria's too."""
    top = _root.find("node") if _root is not None else None
    return top.get("package") or "" if top is not None else ""


def wait_for_touch(x, y, within=30):
    """Until a touch at x, y reaches a window, whose name it gives, and not the notification shade unless that is what was read. Mostly at once. With a window
    opened while Android was still starting it may never, the app drawn and in front all the same: Android counts the window as
    hidden, or the shade, not drawn, lies over it."""
    start = time.time()
    while True:
        name = _takes_touch(x, y)
        if name and (not name.endswith("NotificationShade") or _on_screen() == "com.android.systemui"): break
        if time.time() - start > within: raise OutsideApp(f"Android gives the app no touch for {within} s: {name or 'no window'} takes it")
        time.sleep(1)
    if time.time() - start > 2: print(f"waited {time.time() - start:.0f} s until Android passed touches on", flush=True)
    return name


def wait(rid=None, text=None, contains=None, timeout=15, gone=False):
    end = time.time() + timeout
    while time.time() < end:
        n = find(rid=rid, text=text, contains=contains)
        if (n is not None) != gone:
            return n
        time.sleep(0.7)
    raise TimeoutError(f"wait {'gone ' if gone else ''}{rid or text or contains}")


def has(rid=None, text=None, contains=None):
    return find(rid=rid, text=text, contains=contains) is not None


def _input_text(s):
    # A space right after a word already there, by itself: in one go with what follows, the keyboard once put it behind the next letter.
    if s.startswith(" ") and s.strip():
        shell("input keyevent KEYCODE_SPACE"); time.sleep(0.5); s = s[1:]
    # adb input text needs spaces as %s and shell metacharacters escaped.
    esc = s.replace("\\", "\\\\").replace(" ", "%s").replace("'", "\\'").replace('"', '\\"')
    for ch in "&|;<>()$`":
        esc = esc.replace(ch, "\\" + ch)
    shell(f"input text '{esc}'" if "'" not in s else f'input text "{esc}"')


def _typed_so_far(s):
    """How much of s the focused box ends with (at least 3 characters, else 0): the start of s arrived, its end didn't."""
    for n in nodes():
        if n.get("focused") != "true":
            continue
        t = n.get("text") or ""
        for k in range(len(s) - 1, 2, -1):
            if t.endswith(s[:k]):
                return k
    return 0


def _letters_off(a, b):
    ops = difflib.SequenceMatcher(None, a.lower(), b.lower(), autojunk=False).get_opcodes()
    return sum(max(i2 - i1, j2 - j1) for op, i1, i2, j1, j2 in ops if op != "equal")


def type_text(s):
    _input_text(s)
    # The keys go round through the keyboard, a tap doesn't: on a busy machine a tap right after (Send) can overtake the last
    # letters, and the app sends what the box held by then. Wait until the focused box shows it all (a hidden one: until it has as many dots).
    # The end of a longer text can go missing altogether. The first screen reading waits until the keys had time to arrive, and an end that never arrives is typed again (said in the log).
    time.sleep(min(3.0, 0.05 * len(s)))
    end, start, again, capitals = time.time() + 10, time.time(), 0, 0
    while time.time() < end:
        focused = [n for n in nodes() if n.get("focused") == "true"]; box = [n.get("text") or "" for n in focused]
        hidden = [b for n, b in zip(focused, box) if n.get("password") == "true" or b and not b.strip("•")]
        if hidden:  # an agent's key shows only dots, so what it holds can't be read, only counted
            if len(hidden[0]) == len(s): return
            time.sleep(0.5); continue
        if s in box or not capitals and any(s in b for b in box):  # after a capital the box held these words alone, and an x left over must not pass
            if time.time() - start > 2: print(f"typing caught up after {time.time() - start:.0f} s", flush=True)
            return
        # Android 16's keyboard starts a sentence with a capital though a script types: often, and at times again and again.
        if capitals < 3 and any(b.lower() in (s.lower(), "x" + s.lower() if capitals else None) for b in box):
            capitals += 1
            print(f"typing: the keyboard began {s[:12]!r} with a capital; typing it another way", flush=True)
            _input_without_capital(s); start, end = time.time(), time.time() + 10
            continue
        if time.time() - start > 4 and again < 2:
            k = _typed_so_far(s)
            if k:
                again += 1
                print(f"typing: the box stopped at {s[:k]!r}; typing the rest again", flush=True)
                _input_text(s[k:]); time.sleep(min(3.0, 0.05 * (len(s) - k)))
                end = time.time() + 10
                continue
        # Now and then the keyboard makes another letter of one ("Koo late" for "too late"), or drops one ("ebra sizes").
        if time.time() - start > 4 and again < 2 and any(b and len(b) <= len(s) and 0 < _letters_off(b, s) <= 2 for b in box):
            again += 1
            print(f"typing: the box holds {box!r}, not {s!r}; typing it again", flush=True)
            clear_field(); time.sleep(1); _input_text(s); time.sleep(min(3.0, 0.05 * len(s)))
            end = time.time() + 10
            continue
        time.sleep(1)  # each look is a screen reading, which itself loads a busy phone
    if hidden: print(f"typing: a hidden box shows {len(hidden[0])} characters, not {len(s)}", flush=True); return
    print("typing: the box never showed it " + (f"(it holds {box!r})" if capitals else "(hidden?)"), flush=True)


def _input_without_capital(s):
    """Not after another letter: an x goes first and is taken away again, while the text is still one line long (Home goes to the line's start)."""
    start = s[:12].rstrip()  # End stops before a space at the line's end
    clear_field(); time.sleep(1); _input_text("x" + start); time.sleep(1)
    for key in ("MOVE_HOME", "FORWARD_DEL", "MOVE_END"): shell(f"input keyevent KEYCODE_{key}"); time.sleep(0.3)
    if s != start: _input_text(s[len(start):])
    time.sleep(min(3.0, 0.05 * len(s)))


def clear_field():
    """Up to 120 letters on either side of the cursor, wherever a tap put it. Not Ctrl+A: on Android 14 the end of the tap can undo what it
    chose. Not long presses: each takes 0.4 s."""
    shell("input keyevent " + " ".join(["KEYCODE_DEL"] * 120 + ["KEYCODE_FORWARD_DEL"] * 120))


def add_first_agent(name="Local", url=FAKE_URL, key="emulator-test-key-0123456789"):
    """From the first-run screen to the chat list with the fake agent. When it stops, what the system said about the app's activity is printed."""
    try:
        _add_first_agent_once(name, url, key)
    except TimeoutError:
        log = adb("logcat", "-d", "-s", "ActivityTaskManager", "ActivityManager", check=False).splitlines()
        print("add_first_agent gave up; the system's last words on activities:\n" + "\n".join(log[-60:]), flush=True)
        raise


def _fill(rid, s):
    """Type s into a plain (not hidden) box and see it there; typed again, at most twice, when the keys went missing."""
    for attempt in range(3):
        tap(rid=rid); clear_field(); type_text(s)
        if any(s == n.get("text") for n in nodes()):  # and nothing else in it
            return
        print(f"typing: {rid} still doesn't show {s!r}; again", flush=True)
        time.sleep(2)


def _keyboard_away(slow=6):
    """Only if it is there: Back without it would leave the form. A slow phone still says "shown" for a while after Back, so Back is
    pressed again only when that hasn't changed for [slow] seconds."""
    shown = lambda: "mInputShown=true" in shell("dumpsys input_method")
    time.sleep(0.5)
    for _ in range(2):
        if not shown(): return
        shell("input keyevent KEYCODE_BACK"); until = time.time() + slow
        while shown() and time.time() < until: time.sleep(0.3)


def fill_agent(name, url, key="emulator-test-key-0123456789"):
    """The agent form's three boxes, in any order on the screen: 0.0.2 asks address, key, name; before that it was name, address, key.
    The keyboard goes after each, as it may cover the next. The key box shows only dots: their number is all that can be checked."""
    wait(rid="fieldUrl", timeout=20)
    _fill("fieldName", name); _keyboard_away()  # Save needs a name
    _fill("fieldUrl", url); _keyboard_away()
    tap(rid="fieldKey", timeout=30); clear_field(); type_text(key); _keyboard_away()


def _add_first_agent_once(name, url, key):
    # One tap: an app that falls back to its first screen must be seen as a failure. tap() has waited until Android passes touches on.
    tap(rid="firstRunStart", timeout=40); fill_agent(name, url, key)
    tap(rid="saveAgent"); wait(rid="newChat", timeout=20)


# The menu at the chat list's top. A menu's own tags can't be seen: its items are found by their words.

def _from_menu(item):
    tap(rid="listMenu"); tap(text=item); time.sleep(1)


def open_agents():
    _from_menu("Agents")


def open_app_settings():
    _from_menu("App settings")


def open_saved():
    _from_menu("Saved")


def open_projects():
    _from_menu("Projects")


def open_search():
    if not has(rid="search"): tap(rid="openSearch")
    tap(rid="search")


def open_status(agent):
    """What is known of one of several agents: Details, under the chips once it is chosen."""
    tap(rid=f"filter-{agent}"); tap(rid="agentDetails")


def screenshot(path):
    # The Android 16.1 emulator image crashes its graphics (and restarts its system) on a screenshot: NOSHOT=1 skips them.
    if os.environ.get("NOSHOT") == "1":
        print("screenshot skipped:", path, flush=True)
        return
    with open(path, "wb") as f:
        f.write(subprocess.run([ADB, "exec-out", "screencap", "-p"], capture_output=True).stdout)


def screen_text():
    return [n.get("text") or n.get("content-desc") for n in nodes() if (n.get("text") or n.get("content-desc"))]


if __name__ == "__main__":
    print("\n".join(t for t in screen_text() if t))


def app_crashes(pkg="app.talaria"):
    """Crashes of Talaria itself in the phone's log: another app's crash on the emulator isn't the app's (it made no_crash noisy)."""
    log = adb("logcat", "-d").splitlines()
    return sum(1 for i, l in enumerate(log) if "FATAL EXCEPTION" in l and any(pkg in x for x in log[i:i + 4]))


# ---- the phone made ready, and one more try ----


def network():
    """What the phone uses now, as Android names it ("WIFI", "MOBILE"), or None: nothing, or nothing that works yet."""
    out = shell("dumpsys connectivity"); net = re.search(r"Active default network: (\d+)", out)
    line = next((l for l in out.splitlines() if net and f"network{{{net.group(1)}}}" in l and "VALIDATED" in l), "")
    kind = re.search(r"ni\{(\w+)", line)
    return kind and kind.group(1)


def wait_network(within=120, kind=None):
    """Until the phone reaches the fake agent, and is on [kind] again when that is given: Wi-Fi can take half a minute to come back, and
    coming back is one more change."""
    start = time.time()
    while kind and network() != kind:
        if time.time() - start > within: raise OutsideApp(f"the phone isn't back on {kind}, after {within} s")
        time.sleep(2)
    while "up" not in adb("shell", f"echo -n | nc -w 2 10.0.2.2 {FAKE_PORT} && echo up", check=False):
        if time.time() - start > within: raise OutsideApp(f"the phone can't reach the fake agent, for {within} s")
        time.sleep(2)
    print(f"network: the fake agent answers after {time.time() - start:.0f} s", flush=True)


def _apk_says(apk):
    """(package, version code, version name) of an APK file."""
    tools = sorted(glob.glob(os.path.join(os.path.dirname(os.path.dirname(ADB)), "build-tools", "*", "aapt2")))
    if not tools: raise SystemExit("STOPPED: no aapt2 in the Android SDK, so the build under test can't be checked")
    out = subprocess.run([tools[-1], "dump", "badging", apk], capture_output=True, text=True).stdout
    m = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'", out)
    if m is None: raise SystemExit(f"STOPPED: {apk} is not an app")
    return m.groups()


def _installed(apk):
    """After every install: the phone really has this very build, and it may post notices (else Android's question covers the app)."""
    pkg, code, name = _apk_says(apk)
    said = adb("shell", f"dumpsys package {pkg} | grep -m1 versionCode; sha256sum $(pm path {pkg} | head -1 | cut -d: -f2)", check=False)
    on = re.search(r"versionCode=(\d+)", said)
    with open(apk, "rb") as f: same = hashlib.sha256(f.read()).hexdigest() in said
    if on is None or on.group(1) != code or not same:
        raise SystemExit(f"STOPPED: the phone doesn't have the build under test: {name} ({code}) wanted, version code {on and on.group(1)} on it, same file: {same}")
    adb("shell", f"pm grant {pkg} android.permission.POST_NOTIFICATIONS", check=False)
    print(f"installed {pkg} {name} ({code}), the same file", flush=True)


def _build_under_test():
    apks = [a for a in sys.argv[1:] if a.endswith(".apk")] or [a for a in [os.environ.get("NEWAPK", "")] if a]
    if not apks: raise SystemExit("STOPPED: no build under test: give its .apk, or NEWAPK=<apk>")
    return apks[-1]


def android_started():
    """Until Android has finished starting: before a script's first step, and after a restart the script asked for (which then proves
    nothing about Android: only a later one is Android's own doing)."""
    global _android
    start = time.time(); _android = _android_run()
    shell("input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard")
    # Android says "boot completed", and draws, a minute or more before it is done: its System UI and dozens of its own apps still start.
    # A window opened in that time can stay hidden from touches for good, drawn all the same, while one opened later is fine. So: wait until
    # `am` says the last of them has heard of the start, then see one window that isn't the app's take a touch.
    adb("shell", "timeout 240 am wait-for-broadcast-idle >/dev/null 2>&1", check=False)
    shell("am start -a android.settings.SETTINGS >/dev/null"); time.sleep(2)
    w, h = map(int, re.findall(r"(\d+)x(\d+)", shell("wm size"))[-1])
    wait_for_touch(w // 2, h // 2, within=120)
    shell("input keyevent KEYCODE_HOME; am force-stop com.android.settings")
    if time.time() - start > 6: print(f"waited {time.time() - start:.0f} s until Android had finished starting", flush=True)


def ready():
    """Before a script's first step: Android has finished starting, the build under test is on the phone, and the network is up."""
    global _network_touched
    apk = _build_under_test(); name = _apk_says(apk)[2]
    if os.environ.get("WANT", "") not in name: raise SystemExit(f"STOPPED: the build under test is {name}, not {os.environ['WANT']}")
    android_started()
    try:
        adb("install", "-r", "-d", apk)
    except RuntimeError as e:  # another key, or an older one Android won't put back: the script starts afresh anyway when it is given the build
        if apk not in sys.argv: raise
        print(f"installing afresh ({e})", flush=True)
        adb("uninstall", _apk_says(apk)[0], check=False); adb("install", apk)
    wait_network()
    _network_touched = False
_android = None  # which start of Android this is, see _android_run


def _android_run():
    """Which start of Android this is: another one later means it restarted under the script."""
    return adb("shell", "pidof system_server; cat /proc/sys/kernel/random/boot_id", check=False).split()


def app_trouble(since, pkg="app.talaria"):
    """The app's own crashes and freezes since that phone time, or None. Android's own records too: a cleared log doesn't hide one."""
    box = adb("shell", "dumpsys dropbox --print")
    if "Drop box contents" not in box: raise RuntimeError("Android's crash records can't be read")
    for e in re.split(r"\n=+\n", box):
        m = re.match(r"\s*(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d)\s+(\S+)", e)
        if m and m.group(1) >= since and re.search("anr|crash|wtf|native|tombstone", m.group(2), re.I) and pkg in e: return " ".join(m.groups())
    log = adb("logcat", "-d", "-b", "main,system,crash")
    m = re.search(rf"ANR in {pkg}[^\n]*|FATAL EXCEPTION[^\n]*\n[^\n]*Process: {pkg}[^\n]*|Fatal signal [^\n]*{pkg}[^\n]*", log)
    return m and m.group(0)


def _outside(e, since, android):
    """Why this stop is not the app's, or None. Only what can be shown counts; anything in doubt is the app's."""
    try:
        trouble = app_trouble(since)
        if trouble: print(f"the app itself crashed or froze: {trouble}", flush=True); return None
        if isinstance(e, OutsideApp): return str(e)
        if _android_run() != android: return "Android restarted itself"
        if isinstance(e, TimeoutError):
            # Only with the app's own window in front, and the screen on: over the shade or the lock screen a touch rightly goes elsewhere.
            if _on_screen().startswith("app.talaria") and "mWakefulness=Awake" in adb("shell", "dumpsys power", check=False):
                try: wait_for_touch(*center(_root.find("node")), within=5)
                except OutsideApp as lost: return str(lost)
            if not _network_touched:
                try: wait_network(within=10)
                except OutsideApp as lost: return str(lost)
    except (Exception, SystemExit) as x:
        print(f"why it stopped couldn't be looked up: {x}", flush=True)
    return None


def _run_and_count():
    """Runs the script that imported this file as a child. 0 only when it came to its end, with its count, and no check failed."""
    failed, count = 0, None
    with subprocess.Popen([sys.executable, "-u", *sys.argv], env={**os.environ, "DRIVE_CHILD": "1"}, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace") as p:
        for line in p.stdout:
            print(line, end="", flush=True)
            failed += line.startswith("FAIL")
            count = re.match(r"(\d+)/(\d+) passed", line) or count
    whole = count is not None and count.group(1) == count.group(2) != "0"
    if p.returncode or failed or not whole: return p.returncode or 1
    print("EVERY CHECK PASSED", flush=True)  # run.sh wants this line too
    return 0


def _start():
    if os.environ.get("DRIVE_CHILD") is None: sys.exit(_run_and_count())
    global _android
    since, _android = adb("shell", "date '+%Y-%m-%d %H:%M:%S'").strip(), _android_run()

    def stopped(kind, e, tb):
        sys.__excepthook__(kind, e, tb)
        reason = _outside(e, since, _android)
        print(f"STOPPED outside the app: {reason}" if reason else "STOPPED, and nothing shows it was outside the app", flush=True)

    sys.excepthook = stopped
    ready()


def _is_phone_script():
    """Whether a script is being run with the fake agent's pipe: not a test, not `python3 drive.py`."""
    if __name__ == "__main__" or not getattr(sys.modules["__main__"], "__file__", None): return False
    return len(sys.argv) > 2 and os.path.exists(sys.argv[1]) and stat.S_ISFIFO(os.stat(sys.argv[1]).st_mode)


if _is_phone_script(): _start()
