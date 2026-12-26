#!/usr/bin/env python3
"""The phone on its side with a helper out, a task at work and words in the box. A first install, on Android 14 only (drive.py: 16 can't be turned).

The helpers' bar and the row "Add now / When it's done / If it succeeds" both take room over the box: the conversation must keep some.

Usage: sideways1125.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
"""
import re
import sys
import time

import notify132 as switches
import quick1120 as q
from drive import adb, add_first_agent, app_crashes, bounds, find, has, nodes, screen_text, screenshot, shell, tap, type_text, wait
from quick1120 import OUT, PKG, check, cmd, launch

LEAST_DP = 48  # a line or two of the chat


def keyboard():
    return "mInputShown=true" in shell("dumpsys input_method")


def main():
    q.FIFO, q.LOG, _, new = sys.argv[1:5]
    switches.FIFO, switches.LOG = q.FIFO, q.LOG
    if int(shell("getprop ro.build.version.sdk")) >= 36: print("STOPPED: Android 16 can't be turned here"); return 1
    adb("uninstall", PKG, check=False); adb("install", new); shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
    launch(); add_first_agent(); wait(rid="newChat", timeout=30)
    switches.new_chat_send("zebra copy"); cmd("helpers Wait for the copy"); wait(rid="helpersBar", timeout=45)
    n = q.runs(); tap(rid="composer"); type_text("and the disks"); tap(rid="send")
    end = time.time() + 20
    while q.runs() == n and time.time() < end: time.sleep(0.5)
    cmd("tool df -h"); time.sleep(3); tap(rid="composer"); type_text("also the logs"); time.sleep(1)
    if keyboard(): shell("input keyevent KEYCODE_BACK"); time.sleep(1)
    check("upright_both_there", has(rid="helpersBar") and has(text="Add now"), screen_text())
    density = int(re.findall(r"(\d+)", shell("wm density"))[-1]) / 160

    def room():
        c = find(rid="conversation")
        if c is None: return 0
        b = bounds(c); return round((b[3] - b[1]) / density)

    auto, rot = shell("settings get system accelerometer_rotation").strip(), shell("settings get system user_rotation").strip()
    try:
        shell("settings put system accelerometer_rotation 0"); shell("settings put system user_rotation 1"); time.sleep(4)
        if keyboard(): shell("input keyevent KEYCODE_BACK"); time.sleep(1.5)
        screenshot(f"{OUT}/s1125-sideways.png")
        b = bounds(nodes()[0]); check("it_is_sideways", b[2] - b[0] > b[3] - b[1], b)
        check("sideways_send_and_stop", has(rid="send") and has(rid="stop"), screen_text())
        check("sideways_the_chat_keeps_room", room() >= LEAST_DP, f"{room()} dp")
        tap(rid="composer"); time.sleep(3); screenshot(f"{OUT}/s1125-sideways-keyboard.png"); print("with the keyboard:", keyboard(), room(), "dp for the chat")
        check("sideways_with_the_keyboard_send_is_there", has(rid="send"), screen_text())
        if keyboard(): shell("input keyevent KEYCODE_BACK"); time.sleep(1.5)
    finally:
        shell(f"settings put system user_rotation {rot if rot.isdigit() else 0}"); shell(f"settings put system accelerometer_rotation {auto if auto.isdigit() else 0}")
    time.sleep(3); check("upright_again", has(rid="composer") and has(rid="picker"), screen_text())
    check("no_crash", app_crashes() == 0)
    print(f"{sum(q.res)}/{len(q.res)} passed")
    return 0 if all(q.res) else 1


if __name__ == "__main__":
    sys.exit(main())
