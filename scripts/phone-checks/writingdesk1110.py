#!/usr/bin/env python3
"""The writing desk: the message box pulled up into half the screen with the conversation still above
(and still scrolling), pulled further into the whole screen, and back down. One draft and one cursor; its arrow (or Back)
gives the ordinary box back, and that sends as before. A plain tap on the grip opens it too.

Usage: writingdesk1110.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
"""
import os
import re
import sys
import time

from drive import app_crashes, adb, center, find, has, screenshot, shell, tap, type_text, wait, add_first_agent

FIFO, LOG, OLD, NEW = sys.argv[1:5]
PKG = "app.talaria.staging"
OUT = os.environ.get("OUT", ".")
res = []


def check(name, ok, d=""):
    res.append(bool(ok))
    print(("PASS " if ok else "FAIL ") + name + (" - " + str(d)[:200] if d else ""), flush=True)


def cmd(s):
    with open(FIFO, "w") as f:
        f.write(s + "\n")
    time.sleep(0.8)


def launch():
    for _ in range(12):
        shell(f"am start -n {PKG}/app.talaria.MainActivity")
        time.sleep(5)
        if has(text="Wait"):
            tap(text="Wait"); time.sleep(3)
        if has(rid="firstRunStart") or has(rid="newChat") or has(rid="composer"):
            return


def runs():
    return sum(l.startswith("RUN ") for l in open(LOG).read().splitlines())


def hide_keyboard():
    keyboard = lambda: "mInputShown=true" in shell("dumpsys input_method")
    end = time.time() + 2
    while not keyboard():
        if time.time() > end: return
        time.sleep(0.3)
    shell("input keyevent KEYCODE_BACK"); end = time.time() + 8  # not Escape: Android 16 keeps it up on that
    while keyboard() and time.time() < end: time.sleep(0.3)


def ask(text):
    n = runs(); tap(rid="composer"); type_text(text); tap(rid="send")
    end = time.time() + 20
    while runs() == n and time.time() < end: time.sleep(0.3)
    hide_keyboard()


def height():
    m = re.findall(r"(\d+)x(\d+)", shell("wm size"))
    return int(m[-1][1])  # an override, if any, is listed last


def box(rid):
    n = find(rid=rid)
    return tuple(map(int, re.findall(r"\d+", n.get("bounds")))) if n is not None else None


def swipe(rid, dy):
    x, y = center(wait(rid=rid))
    shell(f"input swipe {x} {y} {x} {y + dy} 400"); time.sleep(1.5)


def pull(x, y, dy):
    """A finger down at x, y, drawn slowly to y + dy and lifted there. Not `input swipe`: on a busy phone its moves can all arrive at once, or
    with the finger already lifted, and the desk counts them."""
    moves = "; ".join(f"input motionevent MOVE {x} {y + dy * i // 8}; sleep 0.1" for i in range(1, 9))
    shell(f"input motionevent DOWN {x} {y}; sleep 0.1; {moves}; input motionevent UP {x} {y + dy}"); time.sleep(1.5)


def pull_grip(dy):
    pull(*center(wait(rid="deskGrip")), dy)


def pull_down_from_full():
    """At full the grip lies under Android's status bar, partly or (when the phone starts with a low bar) altogether, and a pull that starts
    there is Android's own: it opens the shade. So the desk is pulled from the grip's middle, then a little lower each time, as far as the
    title's line, which pulls it too. A NOTE says how much of the top did nothing."""
    x, middle = center(wait(rid="deskGrip")); grip, end = box("deskGrip")[3], box("deskTitle")[3]
    for y in range(middle, end + 1, 15):
        pull(x, y, PULL)
        shell("cmd statusbar collapse"); time.sleep(1)
        if not full(): print(f"pulled from y {y}; the grip is at {(x, middle)}, it ends at y {grip}, the title at y {end}", flush=True); return
        print(f"NOTE: at full a pull down from y {y} did nothing", flush=True)


def text_in_box():
    n = find(rid="composer")
    return (n.get("text") or "") if n is not None else None


def half():
    return has(rid="writingDesk") and has(rid="conversation") and has(rid="picker") and has(rid="send")


def full():
    return has(rid="writingDesk") and not has(rid="conversation") and not has(rid="picker") and has(rid="send")


def closed():
    return has(rid="composer") and not has(rid="writingDesk") and has(rid="conversation")


adb("uninstall", PKG, check=False)
adb("install", "-r", OLD)
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
shell("wm density reset")
launch()
add_first_agent()
print(adb("install", "-r", NEW).strip().splitlines()[-1])
v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
check("updated", os.environ["WANT"] in v, v)
launch(); wait(rid="newChat", timeout=30)
H = height(); PULL = int(H * 0.12)  # one step of the desk: more than 40 dp, less than 200

# 1. A chat with enough in it to scroll.
tap(rid="newChat"); wait(rid="composer", timeout=20)
LONG = " ".join(f"Paragraph {n} of the answer, long enough to fill a few lines on a phone screen." for n in range(1, 13))
for q in ("first question", "second question", "third question"):
    ask(q); cmd("finish " + LONG); time.sleep(3)
# Now and then the chat rests a little above its end, and the reply's last line, which can be tapped, lies over the whole grip.
if not has(rid="deskGrip"): print("NOTE: the reply's last line covers the grip; scrolling to the end", flush=True); swipe("conversation", -int(H * 0.2))
check("grip_on_box", has(rid="deskGrip"))

# 2. Pulled up by the grip: half the screen, the conversation still above; Send is there too.
tap(rid="composer"); type_text("Draft written on the desk")
pull_grip(-PULL)
screenshot(f"{OUT}/w1110-half.png")
check("pull_up_half", half())
d, c = box("writingDesk"), box("conversation")
check("half_size", d is not None and H * 0.25 < d[1] < H * 0.8, (d, H))
check("chat_above_desk", d is not None and c is not None and c[3] <= d[1] + 2, (c, d))
check("same_draft", text_in_box() == "Draft written on the desk", text_in_box())

# 3. The conversation scrolls on its own while the desk stays.
hide_keyboard()
swipe("conversation", int(H * 0.2)); swipe("conversation", int(H * 0.2))
check("chat_scrolls_above", has(rid="jumpLatest") and has(rid="writingDesk"))

# 4. Further up: the whole screen; down: half, then the ordinary box.
pull_grip(-PULL)
screenshot(f"{OUT}/w1110-full.png")
check("pull_up_full", full())
pull_down_from_full()
check("pull_down_half", half())
pull_grip(PULL)
check("pull_down_closed", closed() and has(rid="send"))
check("draft_kept", text_in_box() == "Draft written on the desk", text_in_box())
check("nothing_sent_from_desk", runs() == 3)

# 5. A plain tap: the grip opens it and makes it larger, the arrow makes it smaller, twice gives the box back; Back closes it, not the chat.
tap(rid="deskGrip"); time.sleep(1.5)
check("tap_opens_half", half())
tap(rid="deskGrip"); time.sleep(1.5)
check("grip_full", full())
tap(rid="writingHalf"); time.sleep(1.5)
check("button_half", half())
tap(rid="writingClosed"); time.sleep(1.5)
check("arrow_closes", closed())
tap(rid="deskGrip"); time.sleep(1.5); hide_keyboard()
shell("input keyevent KEYCODE_BACK"); time.sleep(2)
check("back_closes_desk_not_chat", closed() and has(rid="picker"))

# 6. With the keyboard up the half desk sits above it; typing goes in the same draft.
tap(rid="deskGrip"); time.sleep(2)
screenshot(f"{OUT}/w1110-half-keyboard.png")
d = box("writingDesk")
check("half_with_keyboard", half() and d is not None and d[3] < H, (d, H))
type_text(" and more")
check("typed_on_desk", (text_in_box() or "").endswith(" and more"), text_in_box())
tap(rid="writingClosed"); time.sleep(1.5)

# 7. The ordinary box sends as before.
n = runs(); tap(rid="send")
end = time.time() + 20
while runs() == n and time.time() < end: time.sleep(0.3)
check("sends_from_box", runs() == n + 1)
cmd("finish Done."); time.sleep(2)

check("no_crash", app_crashes() == 0)
print(f"{sum(res)}/{len(res)} passed")
