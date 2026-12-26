#!/usr/bin/env python3
"""The chat list and notices: an agent that waits for you is never "working" on screen, also when the connection drops; notices start with
their state; the list and the tasks sheet say how long is left to answer; another agent asked from a chat opens over it, and "Return to",
Back and the app being closed all keep the way back.
Tags inside bottom sheets can't be seen by uiautomator: the sheets are checked by their words only.

Usage: list1115.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642, its second agent on 8643; WANT = the new version's name)
"""
import os
import re
import sys
import time

from drive import app_crashes, adb, clear_field, find, has, nodes, screenshot, shell, tap, type_text, wait, add_first_agent, fill_agent, open_agents, SECOND_FAKE_URL

FIFO, LOG, OLD, NEW = sys.argv[1:5]
PKG = "app.talaria.staging"
OUT = os.environ.get("OUT", ".")
CHAT = "Disk space on ci-1"
res = []


def check(name, ok, d=""):
    res.append(bool(ok))
    print(("PASS " if ok else "FAIL ") + name + (" - " + str(d)[:200 if ok else 1500] if d else ""), flush=True)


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


def to_list():
    for _ in range(6):
        if has(rid="newChat"):
            return
        shell("input keyevent KEYCODE_BACK"); time.sleep(1.5)
    launch()


def words():
    return [n.get("text") for n in nodes() if n.get("text")]


def seen(within=20, **what):
    try: wait(timeout=within, **what); return True
    except TimeoutError: return False


def notices():
    """(title, text) of each of the app's notices, as Android has them."""
    found = []
    for block in shell("dumpsys notification --noredact").split("NotificationRecord(")[1:]:
        if not re.search(rf"\bpkg={re.escape(PKG)}(\s|$)", block.split("\n", 1)[0]):
            continue
        def extra(name):
            m = re.search(rf"android\.{name}=(?:String|SpannableString) \((.*)\)\s*$", block, re.M)
            return m.group(1) if m else None
        found.append((extra("title") or "", extra("text") or ""))
    return found


def noticed(title, timeout=20):
    end = time.time() + timeout
    while time.time() < end:
        for t in notices():
            if t[0] == title:
                return t
        time.sleep(1)
    return None


adb("uninstall", PKG, check=False)
adb("install", "-r", OLD)
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
launch()
add_first_agent()
print(adb("install", "-r", NEW).strip().splitlines()[-1])
v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
check("updated", os.environ["WANT"] in v, v)
launch(); wait(rid="newChat", timeout=30)
open_agents(); tap(rid="addAgent")
fill_agent("Cloud", SECOND_FAKE_URL)
tap(rid="saveAgent"); wait(rid="saveAgent", gone=True, timeout=30); to_list()

# ---- 1. waiting, in the chat: said once, nothing "works", also without a connection ----
tap(contains=CHAT); wait(rid="composer", timeout=20)
n = runs(); tap(rid="composer"); type_text("clear the caches"); tap(rid="send")
end = time.time() + 20
while runs() == n and time.time() < end: time.sleep(0.3)
hide_keyboard(); cmd("tool df -h"); check("works_first", seen(contains="Working · 1 step"))
cmd("approval sudo rm -rf /var/cache/builds/old"); wait(rid="approvalCard", timeout=30); time.sleep(2)
screenshot(f"{OUT}/e1115-waiting.png")
check("says_it_waits", has(contains="Waiting for you · 1 step"), words())
check("nothing_works", not has(contains="Working") and not has(rid="liveLine"), words())
check("wings_folded", has(rid="wingsFolded") and not has(rid="wings"))
cmd("offline"); lost = seen(contains="Local was waiting for your answer"); time.sleep(1)
screenshot(f"{OUT}/e1115-waiting-offline.png")
check("lost_still_waits", lost, words())
check("lost_nothing_works", not any(re.search("working", w, re.I) for w in words()), words())
check("lost_card", seen(150, contains="be reached") or has(contains="Can't reach"), words())  # it comes after 2 minutes
check("lost_card_agrees", has(contains="Local was waiting for you when the connection dropped") and not any(re.search("keeps? working|still working", w) for w in words()), words())
screenshot(f"{OUT}/e1115-cant-reach.png")
cmd("online"); wait(contains="Reconnecting", gone=True, timeout=60)

# ---- 2. the row, the bar and the sheet: how long is left (the fake's limit is 5 minutes) ----
to_list(); time.sleep(2); screenshot(f"{OUT}/e1115-list.png")
left = [w for w in words() if re.fullmatch(r"([1-4] min left|under 1 min)", w)]
check("row_says_time_left", len(left) == 1, words())
# In NOW its row says it, so the bar isn't there; with the list on the other agent it is.
check("no_bar_beside_its_row", not has(rid="needsYouList"))
tap(rid="filter-Cloud"); time.sleep(1)
check("bar_needs_you", has(rid="needsYouList") and has(contains="1 needs you") and has(text="Show"))
tap(rid="needsYouList"); time.sleep(2); screenshot(f"{OUT}/e1115-sheet.png")
check("sheet_says_time_left", any(re.fullmatch(r"([1-4] min left|under 1 min)", w) for w in words()), words())
shell("input keyevent KEYCODE_BACK"); time.sleep(1.5)

# ---- 3. notices: the state first, the agent on the second line ----
cmd("settle"); time.sleep(2)
check("bar_quiet_when_it_works", has(contains="1 working") and not has(text="Show"))
tap(rid="filter-Local"); time.sleep(1); tap(text="All"); time.sleep(1)
shell("input keyevent KEYCODE_HOME"); time.sleep(3)
cmd("approval sudo reboot")
# Two notices with this title, the approval's own and the working one, which can be some moments apart: one reading in which both are right.
end = time.time() + 20
while True:
    shown = notices(); both = [x for x in shown if x[0] == f"Needs your approval · {CHAT}"]
    agrees = any(x[1] == "Local is waiting for you" for x in both) and not any("Working" in x[0] for x in shown)
    if (agrees and any(x[1] == "Local: sudo reboot" for x in both)) or time.time() > end: break
    time.sleep(1)
check("approval_notice", any(x[1] == "Local: sudo reboot" for x in both), shown)
check("working_notice_agrees", agrees, shown)
cmd("settle"); cmd("finish Caches cleared.")
t = noticed(f"Done · {CHAT}")
check("done_notice", t is not None and t[1] == "Local: Caches cleared.", notices())

# ---- 4. another agent asked from a chat: over it, with the way back ----
launch(); to_list(); tap(contains=CHAT); wait(rid="composer", timeout=20); wait(contains="Caches cleared.", timeout=30); hide_keyboard()
n = runs()


def ask_cloud():
    tap(rid="picker"); time.sleep(2); tap(contains="Ask Cloud instead"); tap(text="Put it in the box"); time.sleep(3); hide_keyboard()  # the words are shown first


ask_cloud(); screenshot(f"{OUT}/e1115-ask-other.png")
check("opens_over_the_chat", seen(contains="Cloud is ready") and seen(contains=f"Return to “{CHAT}”"), words())
tap(rid="returnTo"); check("return_goes_back", seen(contains="Caches cleared."))
ask_cloud(); shell("input keyevent KEYCODE_BACK"); check("back_goes_back", seen(contains="Caches cleared.") and has(rid="composer"), words())
tap(contains="More reply actions"); tap(contains="Ask Cloud about this"); time.sleep(2); tap(text="Put it in the box")
wait(contains="now waits in your next new chat with Cloud", timeout=20); tap(text="OK")  # the question alone was still in that box: said in a window over the new chat
wait(contains="Cloud is ready", timeout=20); hide_keyboard()
check("second_opinion_over_the_chat", seen(contains=f"Return to “{CHAT}”"), words())
# The phone closes the app for room while it is in the background: the new chat comes back, and the way back with it.
shell("input keyevent KEYCODE_HOME"); time.sleep(4); shell(f"am kill {PKG}"); time.sleep(3)
check("app_was_closed", not shell(f"pidof {PKG} || true").strip())
shell(f"am start -n {PKG}/app.talaria.MainActivity"); time.sleep(8); hide_keyboard()
screenshot(f"{OUT}/e1115-after-kill.png")
check("way_back_survives", seen(contains=f"Return to “{CHAT}”"), words())
tap(rid="returnTo"); check("return_after_kill", seen(contains="Caches cleared."))
check("nothing_was_sent", runs() == n, runs() - n)

check("no_crash", app_crashes() == 0)
print(f"{sum(res)}/{len(res)} passed")
