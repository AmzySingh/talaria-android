#!/usr/bin/env python3
"""A message added to the running task is a message of its own: "Not read yet" until the agent has read it, then
as every other, where it was read. Also: two at once, the app closed meanwhile, added during the last answer, a task that ends without it, one
that fails, and 200% text at 320 dp. The fake agent saves the words only with the model's next reply, as the real one does.
What it can't prove: colours (PaletteTest does), and what TalkBack says (AddedMessageTest does).

Usage: added1124.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
"""
import os
import re
import sys
import time

from drive import add_first_agent, adb, app_crashes, bounds, has, nodes, screenshot, shell, tap, type_text, wait

FIFO, LOG, OLD, NEW = sys.argv[1:5]
PKG = "app.talaria.staging"
OUT = os.environ.get("OUT", ".")
res = []


def check(name, ok, d=""):
    res.append(bool(ok))
    print(("PASS " if ok else "FAIL ") + name + (" - " + str(d)[:300] if d else ""), flush=True)


def fake(s):
    with open(FIFO, "w") as f:
        f.write(s + "\n")
    time.sleep(0.8)


def until(cond, timeout=20):
    end = time.time() + timeout
    while time.time() < end:
        if cond(): return True
        time.sleep(0.5)
    return False


def launch():
    for _ in range(12):
        shell(f"am start -n {PKG}/app.talaria.MainActivity")
        if until(lambda: has(rid="firstRunStart") or has(rid="newChat") or has(rid="composer") or has(text="Wait"), 10):
            if has(text="Wait"): tap(text="Wait"); continue
            return


def runs():
    return sum(l.startswith("RUN ") for l in open(LOG).read().splitlines())


def keyboard():
    return "mInputShown=true" in shell("dumpsys input_method")


def hide_keyboard():
    if until(keyboard, 2):
        shell("input keyevent KEYCODE_BACK"); until(lambda: not keyboard(), 8)


def to_list():
    for _ in range(8):
        if has(rid="newChat"): return
        shell("input keyevent KEYCODE_BACK"); until(lambda: has(rid="newChat"), 3)
    launch()


def last(rid):
    n = [x for x in nodes() if x.get("resource-id") == rid]
    return max(n, key=lambda x: bounds(x)[1]) if n else None


def send(text):
    n = runs(); tap(rid="composer"); type_text(text); tap(rid="send"); until(lambda: runs() > n)
    hide_keyboard()


def open_chat():
    until(lambda: has(contains="Check the disks"), 30); tap(contains="Check the disks"); wait(rid="composer", timeout=30)


def done(words):
    fake("finish " + words); wait(contains=words, timeout=30); wait(rid="copyAnswer", timeout=30); still()


def still():
    """Until the newest reply's row stands in one place (the live reply gives way to the history)."""
    seen = []
    def same():
        n = last("copyAnswer"); seen.append(bounds(n) if n is not None else None)
        return len(seen) > 2 and seen[-1] is not None and seen[-1] == seen[-2] == seen[-3]
    until(same, 30)


def steers():
    return sum("/steer" in l for l in open(LOG).read().splitlines())


def add(text):
    """While a task runs, Send adds to it (that's the default)."""
    n = steers(); tap(rid="composer"); type_text(text); tap(rid="send"); ok = until(lambda: steers() == n + 1); hide_keyboard()
    return ok


def tops(text):
    return sorted(bounds(n)[1] for n in nodes() if text in (n.get("text") or ""))


def once_in_order(*texts):
    """Each of [texts] is on the screen once, from the top down."""
    at = [tops(t) for t in texts]
    return all(len(a) == 1 for a in at) and [a[0] for a in at] == sorted(a[0] for a in at)


def unread():
    return len(tops("Not read yet"))


adb("uninstall", PKG, check=False)
adb("install", "-r", OLD)
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
shell("settings put system font_scale 1.0"); shell("wm density reset")
launch(); add_first_agent()
print(adb("install", "-r", NEW).strip().splitlines()[-1])
v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
check("updated", os.environ["WANT"] in v, v)
launch(); wait(rid="newChat", timeout=30); tap(rid="newChat"); wait(rid="composer", timeout=20)

# ---- 1. at once, not read; read when the next step begins ----
send("Check the disks"); fake("step df -h"); wait(contains="df -h", timeout=20)
check("added_once", add("Also look at var"))
check("it_is_a_message_at_once", until(lambda: once_in_order("Also look at var", "Not read yet")), (tops("Also look at var"), tops("Not read yet")))
screenshot(f"{OUT}/e1124-unread.png")
fake("stepok"); time.sleep(3); check("the_end_of_a_step_proves_nothing", unread() == 1)
fake("step du -sh /var"); check("read_when_the_next_step_begins", until(lambda: unread() == 0 and len(tops("Also look at var")) == 1))
screenshot(f"{OUT}/e1124-read.png")

# ---- 2. two more, and the app closed meanwhile ----
add("And the home folder"); add("Then stop"); check("two_wait", until(lambda: unread() == 2), unread())
shell("input keyevent KEYCODE_HOME"); shell(f"am force-stop {PKG}"); until(lambda: not shell(f"pidof {PKG} || true").strip())
launch(); to_list(); open_chat(); check("still_there_after_a_restart", until(lambda: unread() == 2 and once_in_order("Also look at var", "And the home folder", "Then stop")), unread())
fake("stepok"); fake("step du -sh /home"); check("both_read", until(lambda: unread() == 0))
fake("stepok"); done("All three are fine.")
check("all_in_order_at_the_end", until(lambda: once_in_order("Also look at var", "And the home folder", "Then stop", "All three are fine.")))
check("no_marker_no_offer", not has(contains="OUT-OF-BAND") and not has(contains="reach the agent in time"))
n = steers(); check("each_posted_once", n == 3, n)
to_list(); open_chat(); check("opened_again_the_same", until(lambda: once_in_order("Also look at var", "And the home folder", "Then stop", "All three are fine.")) and unread() == 0)

# ---- 3. added during the last answer: a second answer in the same task ----
send("Is it up"); fake("delta It is up now."); wait(contains="It is up now.", timeout=20); add("And the other one")
fake("goeson It is up now."); fake("delta The other one"); fake("finish The other one is down.")
check("both_answers_and_the_message_between", until(lambda: once_in_order("It is up now.", "And the other one", "The other one is down.") and unread() == 0, 30), [tops(t) for t in ("It is up now.", "And the other one", "The other one is down.")])
screenshot(f"{OUT}/e1124-second.png"); still()

# ---- 4. the task fails without it: the agent may still hand it on ----
send("Try the key"); fake("delta Trying"); wait(contains="Trying", timeout=20); add("Mind the port"); fake("fail Error code: 401 - invalid key")
check("may_still_get_it", until(lambda: has(contains="may still get this with your next message"), 30) and not has(contains="Send now?"))
screenshot(f"{OUT}/e1124-left.png")
send("Again please"); fake("step uptime")
check("the_next_task_had_it", until(lambda: not has(contains="may still get this") and unread() == 0 and len(tops("Mind the port")) == 1, 30), tops("Mind the port"))
fake("stepok"); done("The port is fine.")

# ---- 5. stopped before it was read: it is offered, once ----
send("Wait a while"); fake("delta Waiting"); wait(contains="Waiting", timeout=20); add("Too late for this"); check("not_read", until(lambda: unread() == 1))
tap(rid="stop"); check("offered_after_the_stop", until(lambda: has(contains="reach the agent in time"), 60)); check("not_twice", len(tops("Too late for this")) <= 1 and unread() == 0, tops("Too late for this"))
screenshot(f"{OUT}/e1124-offered.png")

# ---- 6. at 200% on a narrow phone ----
shell("settings put system font_scale 2.0"); shell("wm density 540"); launch(); to_list(); tap(rid="newChat"); wait(rid="composer", timeout=30)
send("Big words"); fake("step ls"); add("Added in big words"); check("large_still_says_it", until(lambda: unread() == 1))
width = int(re.findall(r"(\d+)x\d+", shell("wm size"))[-1])
box = [bounds(n) for n in nodes() if any(t in (n.get("text") or "") for t in ("Added in big words", "Not read yet"))]
check("nothing_off_the_screen", len(box) == 2 and all(0 <= b[0] and b[2] <= width for b in box), (box, width))
screenshot(f"{OUT}/e1124-unread-large.png")
shell("settings put system font_scale 1.0"); shell("wm density reset")

check("no_crash", app_crashes() == 0)
print(f"{sum(res)}/{len(res)} passed")
