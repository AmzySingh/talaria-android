#!/usr/bin/env python3
"""The chat's name as its top line, with the agent, model and thinking level under it.

A tap on either line opens the picker; a chat without a name has the second line only; a name typed with /title is there at once
and the conversation stays where it is; long names. Where the screen is short for its text size (320 dp wide with text at 200%, and
sideways, Android 14 only) the name isn't shown, only read out, and the bar stays small.
The bar is one button: it is found as that, by its words, and tapped in its upper and its lower half.

Usage: title002.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
"""
import atexit
import os
import re
import sys
import time

from drive import adb, add_first_agent, app_crashes, bounds, dump, find, has, nodes, screenshot, shell, tap, type_text, wait

FIFO, LOG, OLD, NEW = sys.argv[1:5]
PKG = "app.talaria.staging"
OUT = os.environ.get("OUT", ".")
DISK = "Disk space on ci-1"
LONG = "Move the photo backup to the new network drive and then check every file"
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


def until(cond, within=20):
    end = time.time() + within
    while time.time() < end:
        if cond(): return True
        time.sleep(0.4)
    return bool(cond())


def keyboard():
    return "mInputShown=true" in shell("dumpsys input_method")


def hide_keyboard():
    time.sleep(1)
    if keyboard():
        shell("input keyevent KEYCODE_ESCAPE"); time.sleep(1)
        if keyboard():  # Android 16 keeps it up on Escape: Back takes it away first
            shell("input keyevent KEYCODE_BACK"); until(lambda: not keyboard(), 8)


def to_list():
    for _ in range(6):
        if has(rid="newChat"): return
        shell("input keyevent KEYCODE_BACK"); time.sleep(1.5)
    launch()


def bar_text():
    """All words of the bar, read from one look at the screen: on the button itself or on what lies inside it."""
    root = dump(); bar = find(rid="picker", root=root)
    if bar is None: return ""
    l, t, r, b = bounds(bar)
    said = [n.get("text") or n.get("content-desc") or "" for n in nodes(root) if within(bounds(n), (l, t, r, b))]
    return " | ".join(w for w in said if w)


def within(a, b):
    return b[0] <= a[0] and b[1] <= a[1] and a[2] <= b[2] and a[3] <= b[3] and a[2] > a[0]


def named(words):
    return words in bar_text()


def at(**what):
    n = find(**what)
    return bounds(n) if n is not None else (0, 0, 0, 0)


def dp(px):
    said = re.findall(r"density: (\d+)", shell("wm density"))  # the override comes last
    return px * 160 / int(said[-1])


def tap_half(upper):
    wait(rid="picker", timeout=20); x1, y1, x2, y2 = at(rid="picker"); h = y2 - y1
    shell(f"input tap {(x1 + x2) // 2} {y1 + h // 4 if upper else y2 - h // 4}")


def sheet():
    """The picker is open: its own words, as tags inside a sheet can't be seen."""
    return has(text="ALL MODELS") or has(text="Done")


def opens_the_picker(upper):
    tap_half(upper); ok = until(sheet, 15)
    if ok: shell("input keyevent KEYCODE_BACK")
    return until(lambda: not sheet() and has(rid="picker"), 15) and ok


def bar_whole(label):
    """The bar between the arrow and the magnifying glass, the conversation below it; nothing over anything else."""
    bar, back, glass, dots, chat = at(rid="picker"), at(contains="Back to chats"), at(contains="Find in this chat"), at(contains="Chat options"), at(rid="conversation")
    d = dict(bar=bar, back=back, glass=glass, dots=dots, chat=chat)
    check(f"{label}_side_by_side", 0 < back[2] <= bar[0] and bar[2] <= glass[0] and glass[2] <= dots[0] and dots[2] <= chat[2], d)
    check(f"{label}_over_the_chat", bar[1] < bar[3] <= chat[1] + 2, d)
    check(f"{label}_a_finger_high", dp(bar[3] - bar[1]) >= 47, dp(bar[3] - bar[1]))


def back_to_normal():
    shell("settings put system font_scale 1.0"); shell("wm density reset")


atexit.register(back_to_normal)  # also when it stops halfway: the next script starts at normal size
adb("uninstall", PKG, check=False)
adb("install", "-r", OLD)
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
launch()
add_first_agent()
print(adb("install", "-r", NEW).strip().splitlines()[-1])
v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
check("updated", os.environ["WANT"] in v, v)
launch(); wait(rid="newChat", timeout=30)

# ---- the name first, and both lines open the picker ----
tap(contains=DISK); wait(rid="composer", timeout=20); hide_keyboard()
check("the_name_is_there", until(lambda: named(DISK)), bar_text())
bar_whole("usual"); screenshot(f"{OUT}/t002-usual.png")
check("name_opens_the_picker", opens_the_picker(upper=True))
check("second_line_opens_the_picker", opens_the_picker(upper=False))

# ---- a new chat has no name; one typed is there at once, and what is on screen stays where it is ----
to_list(); tap(rid="newChat"); wait(rid="composer", timeout=20); hide_keyboard()
check("no_name_for_a_new_chat", has(rid="picker") and "Local" in bar_text() and not named(DISK), bar_text())
n = runs(); tap(rid="composer"); type_text("look at the backup"); tap(rid="send"); check("asked", until(lambda: runs() == n + 1))
hide_keyboard(); cmd("finish The backup is fine."); wait(text="The backup is fine.", timeout=30); until(lambda: not has(rid="stop"), 20); time.sleep(2)
before = at(text="The backup is fine.")
check("still_none_after_the_first_message", not named("look at the backup"), bar_text())
for i, words in enumerate(("Backup check", LONG)):
    tap(rid="composer"); type_text(f"/title {words}"); tap(rid="send")
    check(f"named_at_once_{i}", until(lambda: named(words), 10), bar_text())
    hide_keyboard(); time.sleep(1)
    check(f"nothing_jumped_{i}", at(text="The backup is fine.") == before, (before, at(text="The backup is fine.")))
check("a_name_is_no_message", runs() == n + 1, runs() - n)
bar_whole("long_name"); screenshot(f"{OUT}/t002-long.png")

# ---- 0.0.6: the "/" menu: skills first, no command that can't work, and the keys of a keyboard (`input keyboard keyevent`: without that word a key says it comes from nowhere) ----
def rows():
    """The menu's rows on screen, from the top."""
    return [n.get("resource-id")[6:] for n in sorted((n for n in nodes() if (n.get("resource-id") or "").startswith("slash-")), key=lambda n: bounds(n)[1])]


def words():
    n = find(rid="composer")
    return (n.get("text") or "") if n is not None else ""


m = runs()
tap(rid="composer"); type_text("/"); wait(rid="slashMenu", timeout=20); until(lambda: len(rows()) > 1); time.sleep(1); shown = rows(); screenshot(f"{OUT}/t002-menu.png")
heads = at(text="Skills"), at(text="Commands")
check("skills_first", shown and shown[0] not in ("/new", "/model") and heads[0][3] > 0 and (heads[1][3] == 0 or heads[0][1] < heads[1][1]), (shown, heads))
type_text("stop"); check("no_stop_with_nothing_running", until(lambda: has(text="Nothing is running")) and not has(rid="slash-/stop"), rows())
shell("input keyevent " + " ".join(["KEYCODE_DEL"] * 4)); until(lambda: words() == "/")
type_text("mo"); wait(rid="slash-/model", timeout=20); shell("input keyboard keyevent KEYCODE_ENTER"); check("enter_picks_model", until(sheet, 15)); shell("input keyevent KEYCODE_BACK"); until(lambda: not sheet() and has(rid="picker"), 15)
tap(rid="composer"); type_text("/re"); wait(rid="slash-/retry", timeout=20); shell("input keyboard keyevent KEYCODE_ENTER"); check("enter_only_puts_retry_in_the_box", until(lambda: words() == "/retry"), words())
shell("input keyboard keyevent KEYCODE_ESCAPE"); check("esc_closes_the_menu", until(lambda: not has(rid="slashMenu")) and words() == "/retry", words())
time.sleep(2); check("the_menu_sent_nothing", runs() == m, runs() - m)
tap(rid="composer"); shell("input keyevent " + " ".join(["KEYCODE_DEL"] * 6)); check("box_empty_again", until(lambda: "/" not in words()), words()); hide_keyboard()

# ---- 320 dp wide, text at 200%: too short a screen for the name, which is still read out ----
w = int(re.search(r"(\d+)x(\d+)", shell("wm size")).group(1))
shell("settings put system font_scale 2.0"); shell(f"wm density {w * 160 // 320}"); time.sleep(3)
launch(); wait(rid="composer", timeout=30); hide_keyboard(); until(lambda: named(LONG))
bar_whole("large"); screenshot(f"{OUT}/t002-large.png")
large = dp(at(rid="picker")[3] - at(rid="picker")[1])  # two lines of the smaller text, and Fast isn't on; the name would add 46
check("large_the_name_is_read_out_but_not_shown", named(LONG) and large <= 90, (large, bar_text()))
check("large_opens_the_picker", opens_the_picker(upper=True) and opens_the_picker(upper=False))
back_to_normal(); time.sleep(3); launch(); wait(rid="composer", timeout=30)

# ---- sideways: the same ----
if int(shell("getprop ro.build.version.sdk")) >= 36: print("sideways not looked at: Android 16 can't be turned here (drive.py)")
else:
    auto, rot = shell("settings get system accelerometer_rotation").strip(), shell("settings get system user_rotation").strip()
    try:
        shell("settings put system accelerometer_rotation 0"); shell("settings put system user_rotation 1"); time.sleep(3)
        launch(); wait(rid="composer", timeout=30); hide_keyboard(); until(lambda: named(LONG))
        high = dp(at(rid="picker")[3] - at(rid="picker")[1])
        check("sideways_name_read_out_bar_small", named(LONG) and high <= 60, (high, bar_text())); bar_whole("sideways"); screenshot(f"{OUT}/t002-sideways.png")
        check("sideways_opens_the_picker", opens_the_picker(upper=True))
    finally:  # the phone's rotation goes back even if a step fails
        shell(f"settings put system user_rotation {rot if rot.isdigit() else 0}")
        shell(f"settings put system accelerometer_rotation {auto if auto.isdigit() else 1}"); time.sleep(3)

check("no_crash", app_crashes() == 0)
print(f"{sum(res)}/{len(res)} passed")
