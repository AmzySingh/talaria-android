#!/usr/bin/env python3
"""Each agent's mark in the chat list, the new chat, the picker and an approval's header (never read out by a screen reader), and New chat's
press-and-slide-up to choose the agent; an ordinary tap is as before.

Usage: signature1110.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642, its second agent on 8643;
WANT = the new version's name)
"""
import os
import re
import sys
import time

from drive import app_crashes, adb, center, find, has, nodes, screenshot, shell, tap, type_text, wait, add_first_agent, fill_agent, clear_field, open_agents, SECOND_FAKE_URL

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
    time.sleep(1)
    if "mInputShown=true" in shell("dumpsys input_method"):
        shell("input keyevent KEYCODE_ESCAPE")


def to_list():
    for _ in range(6):
        if has(rid="newChat"):
            return
        shell("input keyevent KEYCODE_BACK"); time.sleep(1.5)
    launch()


def tops(prefix):
    """Resource ids that start with prefix (agent ids are the app's own), with each one's centre."""
    out = {}
    for n in nodes():
        rid = n.get("resource-id") or ""
        if rid.startswith(prefix):
            out[rid] = center(n)
    return out


def chosen(agent_id):
    n = find(rid=f"choose-{agent_id}")
    return n is not None and (n.get("checked") == "true" or n.get("selected") == "true")


def send(text):
    n = runs(); tap(rid="composer"); type_text(text); tap(rid="send")
    end = time.time() + 20
    while runs() == n and time.time() < end: time.sleep(0.3)
    hide_keyboard()


def finger(action, x, y):
    shell(f"input motionevent {action} {x} {y}"); time.sleep(0.4)


def slide_up():
    """Press New chat and slide up; the finger stays down. Returns the button's centre."""
    x, y = center(find(rid="newChat"))
    finger("DOWN", x, y); finger("MOVE", x, y - 60); finger("MOVE", x, y - 160); time.sleep(1)
    return x, y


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

# 1. One agent: sliding up offers nothing to choose; the tap still opens a new chat.
x, y = slide_up()
check("one_agent_nothing_to_choose", not has(rid="pullChoices"))
finger("UP", x, y - 160); time.sleep(1)
tap(rid="newChat"); wait(rid="composer", timeout=20)
check("tap_one_agent", has(rid="composer"))
send("restart the web server"); time.sleep(1); cmd("finish Restarted.")
to_list()

# A second agent: the fake's other one.
open_agents(); tap(rid="addAgent")
fill_agent("Cloud", SECOND_FAKE_URL); tap(rid="saveAgent"); time.sleep(3)
to_list(); time.sleep(2)

# 2. The list: each chat's mark (seen in the screenshot); never a screen-reader stop of its own.
screenshot(f"{OUT}/s1110-list.png")
check("marks_not_read_out", not tops("mark-"), tops("mark-"))
check("names_still_there", has(contains="Local"))

# 3. An ordinary tap: a new chat with the agent used last, as before.
tap(rid="newChat"); wait(rid="composer", timeout=20); time.sleep(2)
choices = tops("choose-")
check("tap_opens_new_chat", has(rid="composer") and len(choices) == 2, choices)
check("no_choices_on_tap", not has(rid="pullChoices"))
screenshot(f"{OUT}/s1110-new-chat.png")
tap(rid="picker"); time.sleep(2); screenshot(f"{OUT}/s1110-picker.png")
check("marks_not_read_in_picker", not tops("mark-"))
shell("input keyevent KEYCODE_BACK"); time.sleep(1)
to_list()

# 4. Press and slide up: the agents above the thumb; let go over Cloud opens Cloud's new chat; nothing is sent.
before = runs()
x, y = slide_up()
rows = tops("pull-")
check("choices_above_thumb", has(rid="pullChoices") and len(rows) == 2 and all(cy < y for _, cy in rows.values()), rows)
screenshot(f"{OUT}/s1110-pull-open.png")
order = sorted(rows.items(), key=lambda kv: kv[1][1])
cloud_rid, (cx, cy) = order[-1]  # agents in the order they were added: Cloud second
cloud_id = cloud_rid[len("pull-"):]
finger("MOVE", order[0][1][0], order[0][1][1]); finger("MOVE", cx, cy)
screenshot(f"{OUT}/s1110-pull-over-cloud.png")
finger("UP", cx, cy); wait(rid="composer", timeout=20); time.sleep(2)
check("released_over_cloud_opens_cloud", chosen(cloud_id), cloud_id)
check("nothing_sent", runs() == before)
to_list()

# 5. Slide back down onto the button, or let go elsewhere: nothing opens.
x, y = slide_up(); rows = tops("pull-")
finger("MOVE", *list(rows.values())[0]); finger("MOVE", x, y); finger("UP", x, y); time.sleep(2)
check("back_down_cancels", has(rid="newChat") and not has(rid="composer") and not has(rid="pullChoices"))
x, y = slide_up()
finger("MOVE", 20, 300); finger("UP", 20, 300); time.sleep(2)
check("elsewhere_cancels", has(rid="newChat") and not has(rid="composer") and not has(rid="pullChoices"))

# 6. With the phone's touch feedback off it still works (the phone just gives no tick).
was = shell("settings get system haptic_feedback_enabled").strip()
shell("settings put system haptic_feedback_enabled 0")
try:
    x, y = slide_up(); rows = tops("pull-"); cx, cy = rows[cloud_rid] if cloud_rid in rows else (x, y)
    finger("MOVE", cx, cy); finger("UP", cx, cy); wait(rid="composer", timeout=20); time.sleep(1)
    check("works_without_haptics", chosen(cloud_id))
finally:  # the phone's setting goes back even if the step fails
    shell(f"settings put system haptic_feedback_enabled {was if was in ('0', '1') else '1'}")
to_list()

# 7. The approval card: the agent's mark before its name.
tap(text="restart the web server") if has(text="restart the web server") else tap(rid="newChat")
wait(rid="composer", timeout=20)
send("update everything")
cmd("approval"); wait(rid="approvalCard", timeout=30); time.sleep(2)
screenshot(f"{OUT}/s1110-approval.png")
check("approval_names_agent", has(contains="wants to run this"))
check("approval_mark_not_read", not tops("mark-"))
tap(rid="choice-deny"); time.sleep(2); cmd("finish Left it alone.")

# 8. The permissions are as before: none for vibration.
perms = shell(f"dumpsys package {PKG} | grep -i 'android.permission'")
check("no_vibrate_permission", "VIBRATE" not in perms)

check("no_crash", app_crashes() == 0)
print(f"{sum(res)}/{len(res)} passed")
