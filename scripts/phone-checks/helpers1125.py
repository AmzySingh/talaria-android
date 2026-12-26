#!/usr/bin/env python3
"""Helpers that work on after the reply: the bar, their list, their steps, the report, and the notice with the app closed. A first install.

Hardest here, as nothing else can show it: Android closes the app, wakes it by its own job, and the notice is posted once. The job is forced
(`cmd jobscheduler run -f`), so nobody waits 15 minutes. The app lock is on for one round; the PIN, the sizes and the text size are put back.

Usage: helpers1125.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
"""
import os
import re
import sys
import time

import notices1123 as lockscreen
import notify132 as switches
import quick1120 as q
from drive import adb, add_first_agent, app_crashes, bounds, find, has, nodes, open_app_settings, screen_text, screenshot, shell, tap, wait
from quick1120 import OUT, PIN, PKG, away, check, cmd, closed_shade, gone, launch, notices, said, to_list

JOB = 222
TASKS = "Look for updates that are waiting|Check how full the disks are|Test the backup of last night"


def until(cond, timeout=45):
    end = time.time() + timeout
    while time.time() < end:
        if cond(): return True
        time.sleep(1)
    return bool(cond())


def send(words, tasks):
    switches.new_chat_send(words); cmd("helpers " + tasks); wait(contains="A helper will report here.", timeout=30)


def waiting():
    """Android has the job of the app."""
    out = shell(f"dumpsys jobscheduler {PKG}") or ""
    return re.search(rf"JOB #\S*/{JOB}\b", out) is not None


def closed():
    """The app away and closed by Android, as it does by itself after a while. Not a force stop: that also forgets the job."""
    away(); time.sleep(4); shell(f"am kill {PKG}")
    return until(lambda: not (adb("shell", f"pidof {PKG}", check=False) or "").strip(), 20)


def woken():
    """Forced, not waited for. No job there is an answer too: once nothing is open, Android has none."""
    out = adb("shell", f"cmd jobscheduler run -f {PKG} {JOB} 2>&1", check=False) or ""; time.sleep(8); return out


def helper_notices():
    return [n for n in notices() if "elper" in n[0] or "A task" in n[0]]


def tall(rid):
    n = find(rid=rid)
    if n is None: return 0
    _, y1, _, y2 = bounds(n); return y2 - y1


def spoken(words):
    """A screen reader's words for a button. (What a tap does, "Show helpers", isn't in Android's dump: HelpersViewTest has those.)"""
    return any(n.get("content-desc") == words for n in nodes())


def colours(name, light=False):
    """The app in one of its nine palettes, by its own settings."""
    to_list(); open_app_settings(); tap(rid="colours"); wait(rid="mode-Dark", timeout=15); tap(rid="mode-Light" if light else "mode-Dark"); time.sleep(0.5)
    for _ in range(6):
        if has(rid=f"look-{name}"): break
        shell("input swipe 540 1500 540 900 300"); time.sleep(0.8)
    tap(rid=f"look-{name}"); time.sleep(1); to_list()


def main():
    q.FIFO, q.LOG, _, new = sys.argv[1:5]
    switches.FIFO, switches.LOG = q.FIFO, q.LOG
    adb("uninstall", PKG, check=False); adb("install", new)
    shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
    launch(); add_first_agent(); wait(rid="newChat", timeout=30)

    # 1. The bar, the list, the steps.
    send("zebra check-up", TASKS); check("bar_comes", until(lambda: has(contains="3 helpers working")), screen_text()); screenshot(f"{OUT}/h1125-bar.png")
    density = int(re.findall(r"(\d+)", shell("wm density"))[-1]) / 160
    check("bar_a_finger_high", tall("helpersBar") >= 47 * density, tall("helpersBar"))
    cmd("helperends 2 All disks are fine."); cmd("helperbreaks 3"); cmd("helperstep 1 ssh web-1 apt list")
    check("bar_counts_down", until(lambda: has(contains="1 helper working")), screen_text())
    tap(rid="helpersBar"); wait(rid="helpers", timeout=15); screenshot(f"{OUT}/h1125-list.png"); check("spoken_way_back_to_the_chat", spoken("Back to the chat"))
    seen = " ".join(screen_text())
    check("list_says_how_each_is", all(w in seen for w in ("Working", "Finished", "Didn't finish", "Look for updates that are waiting")), seen)
    tap(contains="Look for updates"); check("its_steps", until(lambda: has(contains="ssh web-1 apt list"), 20), screen_text()); screenshot(f"{OUT}/h1125-steps.png"); check("spoken_way_back_to_the_helpers", spoken("Back to the helpers"))
    cmd("helperstep 1 ssh nas apt list"); check("a_new_step_comes", until(lambda: has(contains="ssh nas apt list"), 20), screen_text())
    shell("input keyevent KEYCODE_BACK"); time.sleep(1.5); check("back_to_the_list", has(rid="helpers")); shell("input keyevent KEYCODE_BACK"); time.sleep(1.5); check("back_to_the_chat", has(rid="composer"))

    # 2. The report comes by itself, and the bar goes.
    cmd("helperends 1 web-1 has 12 updates."); cmd("helperreport")
    check("report_comes", until(lambda: has(contains="Report from a helper")), screen_text()); screenshot(f"{OUT}/h1125-report.png"); check("spoken_copy", spoken("Copy the helper's report"))
    check("bar_goes", until(lambda: not has(rid="helpersBar"), 20)); check("no_machine_words", not any("ASYNC DELEGATION" in t or "/.hermes" in t for t in screen_text()), screen_text())
    check("seen_here_no_job", until(lambda: not waiting(), 20)); away(); time.sleep(2); check("seen_here_no_notice", not helper_notices(), notices())

    # 3. The app closed: Android wakes it, and it says so once.
    launch(); to_list(); send("zebra copy", "Wait for the copy"); check("job_is_set", until(waiting, 30), shell(f"dumpsys jobscheduler {PKG}")[:600])
    check("closed_by_android", closed()); woken(); check("still_at_work_nothing_said", not helper_notices(), notices())
    closed(); cmd("helperends 1 All 4210 photos are copied."); print(woken()); n = said("Helper reported back · ", 30)
    check("notice_with_the_app_closed", n is not None and "zebra" in n[0] and n[1] == "Local: All 4210 photos are copied.", n or notices())
    check("job_goes", until(lambda: not waiting(), 20)); closed(); woken(); check("said_once", len(helper_notices()) == 1, notices())
    cmd("helperreport"); shell("cmd statusbar expand-notifications"); time.sleep(2); tap(contains="Helper reported back")
    check("tap_opens_the_report", until(lambda: has(contains="Report from a helper") and has(contains="4210 photos")), screen_text()); check("notice_goes", gone("Helper reported back"), notices())

    # 4. A helper that broke off, and an agent that restarted.
    to_list(); send("zebra build", "Wait for the build"); closed(); cmd("helperbreaks 1"); woken()
    check("did_not_finish", said("Helper didn't finish · ", 30) is not None, notices()); launch(); to_list()
    send("zebra sync", "Wait for the sync"); closed(); cmd("helperskilled"); woken(); check("one_look_is_not_enough", not any("Helper stopped" in x[0] for x in notices()), notices())
    time.sleep(35); woken(); n = said("Helper stopped · ", 30); check("restarted_nobody_knows", n is not None and n[1] == "Local restarted while it worked. Nobody knows if it finished.", n or notices())
    cmd("helpersunknown"); launch(); to_list(); tap(contains="zebra sync"); check("no_report_card", until(lambda: has(contains="No report")), screen_text()); screenshot(f"{OUT}/h1125-lost.png")
    before = q.runs(); tap(rid="lostAsk"); time.sleep(2); box = find(rid="composer")
    check("ask_only_types", box is not None and "How is this going" in (box.get("text") or ""), screen_text())
    time.sleep(3); check("nothing_was_sent", q.runs() == before)

    # 5. With the app lock on it says nothing of the chat.
    shell(f"locksettings set-pin {PIN}"); lockscreen.app_lock_touched = True; check("app_lock_on", lockscreen.app_lock(True))
    to_list(); send("zebra tidy", "Wait for the tidying"); closed(); cmd("helperends 1 All tidy, zebra."); woken(); n = said("A task has an update", 30)
    check("lock_on_general_words", n is not None and n[1] == "" and not any("zebra" in x[0] + x[1] or "Local" in x[0] + x[1] for x in helper_notices()), n or notices())
    off = lockscreen.app_lock(False); check("app_lock_off_again", off); lockscreen.app_lock_touched = not off

    # 6. Large text on a narrow screen, and sideways.
    to_list(); send("zebra sizes", TASKS); until(lambda: has(contains="3 helpers working"))
    size = re.findall(r"(\d+)x(\d+)", shell("wm size"))[-1]; w, h = map(int, size)
    shell("settings put system font_scale 2.0"); shell(f"wm density {int(w / 320 * 160)}"); launch(); check("large_bar", until(lambda: has(contains="3 helpers working")), screen_text()); screenshot(f"{OUT}/h1125-large.png")
    tap(rid="helpersBar"); wait(rid="helpers", timeout=15); screenshot(f"{OUT}/h1125-large-list.png"); check("large_list_whole_task", has(contains="Look for updates that are waiting"), screen_text())
    shell("input keyevent KEYCODE_BACK"); shell("settings put system font_scale 1.0"); shell("wm density reset"); time.sleep(2)
    shell(f"wm size {h}x{w}"); time.sleep(3); launch(); check("sideways_bar_and_box", until(lambda: has(rid="helpersBar") and has(rid="composer")), screen_text()); screenshot(f"{OUT}/h1125-sideways.png")
    shell("wm size reset"); time.sleep(3)

    # 7. Each palette, to look at: the bar and the list; and the "No report" card in the two light ones.
    launch(); to_list(); send("zebra colours", TASKS); until(lambda: has(contains="3 helpers working")); cmd("helperends 2 All disks are fine."); cmd("helperbreaks 3")
    for name in ("Obsidian", "Graphite", "Ember", "Aegean", "Laurel", "Amethyst", "Marble", "Daylight", "Night Gold"):
        light = name in ("Marble", "Daylight"); short = name.replace(" ", ""); colours(name, light); tap(contains="zebra colours")
        check(f"bar_in_{short}", until(lambda: has(contains="1 helper working"), 20), screen_text()); screenshot(f"{OUT}/h1125-{short}-bar.png")
        tap(rid="helpersBar"); wait(rid="helpers", timeout=15); screenshot(f"{OUT}/h1125-{short}-list.png"); shell("input keyevent KEYCODE_BACK"); time.sleep(1)
        if light: to_list(); tap(contains="zebra sync"); check(f"no_report_in_{short}", until(lambda: has(contains="No report"), 20)); screenshot(f"{OUT}/h1125-{short}-lost.png")

    check("no_crash", app_crashes() == 0)
    print(f"{sum(q.res)}/{len(q.res)} passed")
    return 0 if all(q.res) else 1


if __name__ == "__main__":
    try: code = main()
    finally:
        shell("settings put system font_scale 1.0"); shell("wm density reset"); shell("wm size reset"); lockscreen.put_back({})
    sys.exit(code)
