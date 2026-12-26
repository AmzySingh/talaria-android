#!/usr/bin/env python3
"""The decision desk: an approval pulled up (or opened by its button) over the chat, the agent's name
pinned at the top, the whole command scrolling, the buttons at the bottom. Gestures only change the view; an answer is a tap.
Back, "Back to chat", a pull down, an answer or a settled approval give the chat back. Android 14 only: it is turned sideways.

Usage: desk1110.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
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


def reqs(part):
    return sum(1 for l in open(LOG).read().splitlines() if l.startswith("REQ ") and part in l)


def runs():
    return sum(l.startswith("RUN ") for l in open(LOG).read().splitlines())


def hide_keyboard():
    time.sleep(1)
    if "mInputShown=true" in shell("dumpsys input_method"):
        shell("input keyevent KEYCODE_ESCAPE")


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


def reopen_chat(title="restart all the workers"):
    """A new font size makes Android start the app's screen again (font scale isn't among the changes the
    app handles itself), and it comes back on the chat list: open the chat again."""
    time.sleep(3)
    if not has(rid="composer"):
        print("font size: the app came back on the chat list; opening the chat again", flush=True)
        tap(contains=title); wait(rid="composer", timeout=20); time.sleep(1)


def on_desk():
    return has(rid="approvalDesk") and not has(rid="approvalCard") and not has(rid="composer")


def back_in_chat():
    return has(rid="approvalCard") and has(rid="composer") and not has(rid="approvalDesk")


LONG = "cd /srv/app && " + " && ".join(f"sudo systemctl restart worker{n}.service" for n in range(1, 31))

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
H = height()

# 1. A long command on the card; the button to open it larger is there.
tap(rid="newChat"); wait(rid="composer", timeout=20)
ask("restart all the workers")
cmd("explained " + LONG); wait(rid="approvalCard", timeout=30); time.sleep(2)
screenshot(f"{OUT}/d1110-card.png")
check("open_button_on_card", has(rid="deskOpen"))
answers = reqs("/approval")

# 2. Pulled up by its header: the desk, with nothing answered.
swipe("approvalAgent", -int(H * 0.25)); time.sleep(1)
check("pull_up_opens_desk", on_desk())
screenshot(f"{OUT}/d1110-desk.png")
name, once, deny = box("approvalAgent"), box("choice-once"), box("choice-deny")
check("name_at_top", name is not None and name[1] < H / 3, name)
check("buttons_in_thumb_reach", once is not None and deny is not None and once[1] > H / 2 and deny[3] < H, (once, deny, H))
check("gesture_never_answers", reqs("/approval") == answers)

# 3. The command scrolls; the name and the buttons stay where they are.
for _ in range(4): swipe("deskMiddle", -int(H * 0.3))
screenshot(f"{OUT}/d1110-desk-scrolled.png")
check("command_end_in_view", has(contains="worker30.service"))
check("name_and_buttons_stay", box("approvalAgent") == name and box("choice-deny") == deny, (box("approvalAgent"), box("choice-deny")))
check("scrolling_never_answers", reqs("/approval") == answers)

# 4. Back gives the chat back (not the chat list); the plain button opens it; "Back to chat" and a pull down close it.
shell("input keyevent KEYCODE_BACK"); time.sleep(2)
check("back_closes_desk", back_in_chat())
tap(rid="deskOpen"); time.sleep(1.5)
check("button_opens_desk", on_desk())
tap(rid="deskClose"); time.sleep(1.5)
check("back_to_chat_closes", back_in_chat())
swipe("approvalAgent", -int(H * 0.25))
swipe("deskTop", int(H * 0.25))
check("pull_down_closes", back_in_chat())
check("still_nothing_answered", reqs("/approval") == answers)

# 5. The wider choices open and close on the desk too, and answer nothing by themselves.
tap(rid="deskOpen"); time.sleep(1.5)
tap(rid="stopAsking"); time.sleep(1.5)
screenshot(f"{OUT}/d1110-desk-wider.png")
check("wider_choices_on_desk", on_desk() and has(rid="choice-session") and has(rid="choice-always") and has(rid="choice-deny") and not has(rid="choice-once"))
tap(rid="stepBack"); time.sleep(1.5)
for _ in range(12):  # Allow works once the command's end has been on screen
    if not has(rid="deskMore"): break
    tap(rid="deskMore"); time.sleep(1)
check("back_to_the_first_view", on_desk() and has(rid="choice-once") and not has(rid="choice-session") and reqs("/approval") == answers)

# An answer is a tap on the desk: then the chat is back.
tap(rid="choice-once"); time.sleep(3)
check("allowed_from_desk", reqs("/approval") == answers + 1)
check("chat_back_after_answer", has(rid="composer") and not has(rid="approvalDesk"))
cmd("finish All restarted."); wait(contains="All restarted.", timeout=30); time.sleep(2)

# 6. Settled elsewhere (or timed out): the desk goes with it.
ask("reboot the box")
cmd("approval sudo reboot"); wait(rid="approvalCard", timeout=30); time.sleep(2)
tap(rid="deskOpen"); time.sleep(1.5)
n = reqs("/approval")
cmd("settle"); time.sleep(3)
check("settled_closes_desk", has(rid="composer") and not has(rid="approvalDesk") and not has(rid="approvalCard"))
check("nothing_answered_here", reqs("/approval") == n)
cmd("finish Left it."); time.sleep(2)

# 7. Twice the font size: the name and the buttons still fit, the command scrolls between them.
was = shell("settings get system font_scale").strip()
shell("settings put system font_scale 2.0"); time.sleep(3)
try:
    reopen_chat()
    ask("restart them again")
    cmd("approval " + LONG); wait(rid="approvalCard", timeout=30); time.sleep(2)
    tap(rid="deskOpen"); time.sleep(1.5)
    screenshot(f"{OUT}/d1110-desk-bigfont.png")
    once, deny = box("choice-once"), box("choice-deny")
    check("big_font_name_and_buttons", has(rid="approvalAgent") and once is not None and deny is not None and deny[3] < H, (once, deny))
    tap(rid="choice-deny"); time.sleep(2)
    cmd("finish Left them.")  # else step 8's message went to this task as a steer, not a task of its own
    time.sleep(2)
finally:  # the phone's setting goes back even if a step fails
    shell(f"settings put system font_scale {was if re.fullmatch(r'[0-9.]+', was) else '1.0'}")
reopen_chat()

# 8. Sideways: too short to pin both ends, so the desk scrolls as one; the command and Deny can both be reached.
auto, rot = shell("settings get system accelerometer_rotation").strip(), shell("settings get system user_rotation").strip()
shell("settings put system accelerometer_rotation 0"); shell("settings put system user_rotation 1"); time.sleep(3)
try:
    ask("restart them once more")
    cmd("approval " + LONG); wait(rid="approvalCard", timeout=30); time.sleep(2)
    tap(rid="deskOpen"); time.sleep(1.5)
    screenshot(f"{OUT}/d1110-desk-sideways.png")
    check("sideways_command_shown", has(rid="command") and has(contains="worker1.service"))
    n = reqs("/approval")
    for _ in range(8):
        if has(rid="choice-deny"): break
        swipe("deskMiddle" if has(rid="deskMiddle") else "approvalDesk", -300)
    check("sideways_deny_reachable", has(rid="choice-deny"))
    check("sideways_scroll_never_answers", reqs("/approval") == n)
    tap(rid="choice-deny"); time.sleep(2)
    check("sideways_denied", reqs("/approval") == n + 1)
finally:  # the phone's rotation goes back even if a step fails
    shell(f"settings put system user_rotation {rot if rot.isdigit() else 0}")
    shell(f"settings put system accelerometer_rotation {auto if auto.isdigit() else 1}")

check("no_crash", app_crashes() == 0)
print(f"{sum(res)}/{len(res)} passed")
