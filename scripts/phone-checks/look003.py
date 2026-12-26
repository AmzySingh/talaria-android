#!/usr/bin/env python3
"""The look Lilac, replies in soft cards, and the light on the message box's edge.

Lilac is chosen and kept through a restart; a reply stands in one card while it is written and after, in the same place, with the working
line outside it; the edge's light goes round while the agent works and stands still when nothing runs, at an approval and with animations
off; the chat turned sideways (Android 14 only: turning kills 16 on this emulator).

The light is told by pictures of the strip left of the words in the box, where the edge is: two taken a second apart are alike or not.

Usage: look003.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
"""
import os
import struct
import subprocess
import sys
import time

from drive import (ADB, app_crashes, adb, add_first_agent, bounds, find, has, nodes, open_app_settings, screenshot, shell, tap,
                   type_text, wait)

FIFO, LOG, OLD, NEW = sys.argv[1:5]
PKG = "app.talaria.staging"
OUT = os.environ.get("OUT", ".")
res = []


def check(name, ok, d=""):
    res.append(bool(ok))
    print(("PASS " if ok else "FAIL ") + name + (" - " + str(d)[:200] if d else ""), flush=True)


def until(what, timeout=20):
    """What [what] gives, once it gives something: never a fixed time (a slow phone)."""
    end = time.monotonic() + timeout
    while True:
        r = what()
        if r or time.monotonic() > end: return r
        time.sleep(0.5)


def look():
    return [(n.get("resource-id"), n.get("text"), n.get("bounds")) for n in nodes()]


def lines(start, part=""):
    return [l for l in open(LOG).read().splitlines() if l.startswith(start) and part in l]


def cmd(s):
    """Told to the fake agent, and done by it: it writes that down."""
    n = len(lines("CMD "))
    with open(FIFO, "w") as f:
        f.write(s + "\n")
    until(lambda: len(lines("CMD ")) > n)


def answers():
    """What the agent was sent for its approvals, in order."""
    return [l.rsplit(" CHOICE ", 1)[1].strip() for l in lines("REQ ", " CHOICE ")]


def launch():
    def up():
        if has(text="Wait"): tap(text="Wait")  # Android's "isn't responding", on a slow phone
        return has(rid="firstRunStart") or has(rid="newChat") or has(rid="composer")
    for _ in range(6):
        shell(f"am start -n {PKG}/app.talaria.MainActivity")
        if until(up, 12): return


def on_top():
    return PKG in shell("dumpsys activity activities | grep -m1 topResumedActivity || true")


def back():
    was = look(); shell("input keyevent KEYCODE_BACK"); until(lambda: look() != was, 5)


def to_list():
    if not on_top(): launch()
    for _ in range(8):
        if has(rid="newChat"): return
        back()
    launch(); wait(rid="newChat")


def hide_keyboard():
    if until(lambda: "mInputShown=true" in shell("dumpsys input_method"), 2): back()


def ask(text):
    """A new chat with a task that works; the chat stays open."""
    to_list(); tap(rid="newChat"); wait(rid="composer", timeout=20)
    n = len(lines("RUN ")); tap(rid="composer"); type_text(text); tap(rid="send")
    until(lambda: len(lines("RUN ")) > n); hide_keyboard()


def picture():
    """The screen's own pixels: (width, height, bytes, four to a pixel)."""
    raw = subprocess.run([ADB, "exec-out", "screencap"], capture_output=True).stdout
    w, h = struct.unpack("<II", raw[:8]); return w, h, raw[len(raw) - w * h * 4:]


def differs(a, b, box):
    """Which part of [box] isn't the same in both pictures, 0 to 1 (every fourth pixel each way)."""
    w = a[0]; l, t, r, d = box; at = [(y * w + x) * 4 for y in range(t, d, 4) for x in range(l, r, 4)]
    return sum(a[2][i:i + 3] != b[2][i:i + 3] for i in at) / max(1, len(at))


def down_to(rid):
    w, h = map(int, shell("wm size").strip().split()[-1].split("x"))
    for _ in range(12):
        if has(rid=rid): return
        shell(f"input swipe {w // 2} {int(h * 0.70)} {w // 2} {int(h * 0.45)} 500")


def edge():
    """Where the left end of the box's edge is: from the screen's edge to the words, as high as they are."""
    l, t, _, b = bounds(wait(rid="composer")); return 0, t, l, b


def moving():
    """Whether the light goes round: any difference between two pictures a second apart (a quarter of its way)."""
    box = edge(); a = picture(); time.sleep(1); return differs(a, picture(), box) > 0


def light(name, moves):
    # still: three looks in a row, once what came with it has settled; moving: any one
    check(name, until(moving, 20) if moves else until(lambda: not any(moving() for _ in range(3)), 30))


def card():
    n = find(rid="replyCard"); return bounds(n) if n is not None else None


def settled():
    """The card's place once it stays there."""
    last = [None]
    def same():
        now = card(); ok = now is not None and now == last[0]; last[0] = now; return ok
    until(same, 20); return last[0]


def lilac():
    n = find(rid="look-Lilac"); return n is not None and "true" in (n.get("selected"), n.get("checked"))


def looks():
    to_list(); open_app_settings(); down_to("colours"); tap(rid="colours"); wait(rid="mode-Dark")


sdk = int(shell("getprop ro.build.version.sdk"))
motion = shell("settings get global animator_duration_scale").strip()


def animations(scale):
    """[scale] times as long; None: as the phone had it."""
    if scale is not None: shell(f"settings put global animator_duration_scale {scale}")
    elif motion in ("", "null"): shell("settings delete global animator_duration_scale")
    else: shell(f"settings put global animator_duration_scale {motion}")


adb("uninstall", PKG, check=False)
adb("install", "-r", OLD)
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
launch()
add_first_agent()
print(adb("install", "-r", NEW).strip().splitlines()[-1])
v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
check("updated", os.environ["WANT"] in v, v)
launch(); wait(rid="newChat", timeout=30)

try:
    # ---- 1. Lilac ----
    looks(); tap(rid="mode-Dark"); down_to("look-Lilac"); tap(rid="look-Lilac")
    check("lilac_chosen", until(lilac)); screenshot(f"{OUT}/l003-looks.png")
    shell("input keyevent KEYCODE_HOME"); until(lambda: not on_top()); shell(f"am force-stop {PKG}"); launch()
    looks(); down_to("look-Lilac"); check("lilac_kept_through_a_restart", until(lilac))

    # ---- 2. a reply while it is written, and after ----
    ask("check the network please")
    check("nothing_said_no_card", has(rid="liveLine") and card() is None, card())
    light("light_goes_round_while_it_works", True)
    cmd("delta The network is fine. Every machine answers, and nothing was changed."); wait(contains="The network is fine", timeout=30)
    live = settled(); screenshot(f"{OUT}/l003-writing.png")
    words = bounds(find(contains="The network is fine"))
    check("words_in_a_card", live and live[0] < words[0] and live[2] > words[2] and live[1] < words[1] and live[3] > words[3], (live, words))
    line = bounds(find(rid="liveLine")) if has(rid="liveLine") else None
    check("live_line_outside_it", line is None or line[1] >= live[3] or line[3] <= live[1], (line, live))
    cmd("finish The network is fine. Every machine answers, and nothing was changed."); wait(rid="liveLine", gone=True, timeout=30)
    after = settled(); screenshot(f"{OUT}/l003-after.png")
    check("the_same_card_after", after and (after[0], after[2], after[3] - after[1]) == (live[0], live[2], live[3] - live[1]), (live, after))
    check("one_reply_one_card", sum(n.get("resource-id") == "replyCard" for n in nodes()) == 1)
    light("still_when_nothing_runs", False)

    # ---- 3. an approval: the light stands still, and goes on once it is answered ----
    n = len(lines("RUN ")); tap(rid="composer"); type_text("clean up the build"); tap(rid="send"); until(lambda: len(lines("RUN ")) > n); hide_keyboard()
    light("goes_round_again", True)
    cmd("approval rm -rf build/old"); wait(rid="approvalCard", timeout=30); wait(rid="choice-deny")
    light("still_at_an_approval", False); screenshot(f"{OUT}/l003-approval.png")
    check("nothing_answered_by_looking", answers() == [], answers())
    tap(rid="choice-deny"); check("deny_arrives", until(lambda: answers() == ["deny"]), answers()); wait(rid="approvalCard", gone=True, timeout=20)
    light("goes_on_after_the_answer", True)

    # ---- 4. without animations ----
    animations(0); light("still_without_animations", False); screenshot(f"{OUT}/l003-noanim.png")
    animations(None); light("and_round_again", True)

    # ---- 5. sideways ----
    if sdk >= 36: print("left out on Android 16: sideways", flush=True)
    else:
        # What to say after a Deny has all the room of so low a screen: away with it, or no conversation is in sight.
        if has(text="Dismiss"): tap(text="Dismiss"); until(lambda: not has(text="Dismiss"))
        shell("settings put system accelerometer_rotation 0"); shell("settings put system user_rotation 1")
        wide = lambda: (lambda b: b[2] > b[3])(bounds(nodes()[1]))
        check("sideways_box_and_card", until(lambda: wide() and has(rid="composer") and has(rid="conversation"))); screenshot(f"{OUT}/l003-sideways.png")
        shell("settings put system user_rotation 0"); until(lambda: not wide())
    cmd("finish Done."); wait(rid="liveLine", gone=True, timeout=30)
finally:
    animations(None)
    if sdk < 36: shell("settings put system user_rotation 0")

check("no_crash", app_crashes() == 0)
print(f"{sum(res)}/{len(res)} passed")
