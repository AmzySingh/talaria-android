#!/usr/bin/env python3
"""Reading a reply. A new long reply opens at its "Worked for" line; the finished log in chapters; Outline beside
"Jump to latest"; a long question folded; the full-screen table's size, hint and fade; a line of code without a header.

Usage: reading1122.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
Where the reply opened is printed ("OPENED ...").
"""
import os
import re
import sys
import time

from drive import adb, app_crashes, dump, find, has, nodes, screenshot, shell, tap, type_text, wait, add_first_agent

FIFO, LOG, OLD, NEW = sys.argv[1:5]
PKG = "app.talaria.staging"
OUT = os.environ.get("OUT", ".")
res = []


def check(name, ok, d=""):
    res.append(bool(ok))
    print(("PASS " if ok else "FAIL ") + name + (" - " + str(d)[:200] if d != "" else ""), flush=True)


def until(cond, timeout=30):
    """Waits for something to be so, however slow the phone is. False: it never was."""
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        if cond():
            return True
        time.sleep(0.4)
    return False


def lines():
    return open(LOG).read().splitlines()


def runs():
    return sum(l.startswith("RUN ") for l in lines())


def cmd(s):
    n = sum(l == f"CMD {s}" for l in lines())
    with open(FIFO, "w") as f:
        f.write(s + "\n")
    if not until(lambda: sum(l == f"CMD {s}" for l in lines()) > n):
        raise TimeoutError(f"the fake didn't take: {s}")


def launch():
    for _ in range(12):
        shell(f"am start -n {PKG}/app.talaria.MainActivity")
        if until(lambda: has(rid="firstRunStart") or has(rid="newChat") or has(rid="composer") or has(text="Wait"), 10):
            if not has(text="Wait"):
                return
            tap(text="Wait")
    raise TimeoutError("the app didn't open")


def keyboard():
    return "mInputShown=true" in shell("dumpsys input_method")


def send(*pieces):
    """A long text goes in pieces, each one seen in the box before the next: in one go a busy phone drops keys."""
    n = runs()
    tap(rid="composer")
    for piece in pieces:
        type_text(piece)
    tap(rid="send")
    if not until(lambda: runs() > n):
        raise TimeoutError("the message didn't reach the fake")
    if keyboard():
        shell("input keyevent KEYCODE_ESCAPE")
        if not until(lambda: not keyboard(), 5):  # Android 16 keeps it up on Escape: Back takes it away first
            shell("input keyevent KEYCODE_BACK"); until(lambda: not keyboard(), 5)


def to_list():
    for _ in range(8):
        if has(rid="newChat"):
            return
        shell("input keyevent KEYCODE_BACK")
        until(lambda: has(rid="newChat"), 4)
    raise TimeoutError("back to the chat list")


def bounds(n):
    return tuple(map(int, re.findall(r"-?\d+", n.get("bounds"))))


def still():
    """The screen once it has stopped moving: two looks alike."""
    before = None
    for _ in range(25):
        root = dump()
        now = [(n.get("text"), n.get("bounds")) for n in nodes(root)]
        if now == before:
            return root
        before = now
        time.sleep(0.4)
    return root


def swipe(up=False):
    """Moves the conversation by about a third of itself, slowly enough not to fling."""
    x1, y1, x2, y2 = bounds(find(rid="conversation"))
    a, b = y1 + (y2 - y1) // 4, y1 + (y2 - y1) * 3 // 5
    if up:
        a, b = b, a
    shell(f"input swipe {(x1 + x2) // 2} {a} {(x1 + x2) // 2} {b} 700")
    still()


def where():
    """(how far the worked line is under the top of the conversation in dp or None, the first and the last paragraph seen)"""
    root = still()
    density = int(re.findall(r"\d+", shell("wm density"))[-1]) / 160
    top = bounds(find(rid="conversation", root=root))[1]
    log = find(rid="logHeader", root=root)
    seen = [n.get("text") for n in nodes(root) if re.match(r"(Paragraph \d+ of|The upgrade is done|That is all of it)", n.get("text") or "")]
    return (None if log is None else round((bounds(log)[1] - top) / density), seen[0][:22] if seen else None, seen[-1][:22] if seen else None)


adb("uninstall", PKG, check=False)
adb("install", "-r", OLD)
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
launch()
add_first_agent()
adb("install", "-r", NEW)
version = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
launch(); wait(rid="newChat", timeout=30)

# 1. READ-1: the reply comes while the list is open, and is longer than the screen.
tap(rid="newChat"); wait(rid="composer", timeout=20)
send("Upgrade the server please")
to_list()
cmd("chapters")
wait(contains="Upgrade the server please", timeout=30)
# Its row says how it ended once the reply is in: until then it still works.
until(lambda: has(contains="The upgrade is done"), 30)
tap(contains="Upgrade the server please"); wait(rid="conversation", timeout=20)
until(lambda: has(contains="Paragraph ") or has(contains="That is all of it"), 30)
until(lambda: has(rid="logHeader"), 20)
at, first, last = where()
print(f"OPENED {version}: worked line {'not on screen' if at is None else str(at) + ' dp under the top'}; from '{first}' to '{last}'", flush=True)
screenshot(f"{OUT}/reading1122-opened.png")
check("updated", os.environ["WANT"] in version, version)
check("opens_at_the_worked_line", at is not None and -2 <= at <= 30, at)
check("its_first_words_under_it", first is not None and first.startswith("The upgrade is done"), first)
check("not_its_end", not has(contains="That is all of it"))

# 2. READ-5: chapters.
tap(rid="logHeader"); wait(contains="Containers are fine", timeout=15); still()
check("chapters", has(text="Start") and has(text="2 steps") and has(contains="upgrading packages next.") and has(text="3 steps · 1 failed") and has(contains="Upgrade done; checking services."))
check("failed_step_in_sight", has(contains="nosuchpackage") and not has(contains="docker images"))
screenshot(f"{OUT}/reading1122-chapters.png")
tap(contains="Containers are fine"); wait(contains="apt-get update", timeout=15)
check("a_chapter_opens", has(contains="apt-get upgrade") and not has(contains="docker images"))
shell("input keyevent KEYCODE_BACK"); wait(contains="Containers are fine", gone=True, timeout=15)  # the steps are in a sheet

# 3. READ-13, at the end of the reply; HAND-6 on the way up again.
for _ in range(4):
    if not has(rid="jumpLatest"):
        break
    tap(rid="jumpLatest"); still()
wait(contains="That is all of it", timeout=20)
check("short_code_has_no_header", has(contains="docker ps") and not has(text="bash"))
swipe(); swipe()
wait(rid="jumpLatest", timeout=15)
check("nothing_to_outline_yet", not has(rid="jumpOutline"))  # one question, no headings

# 4. READ-12: a long question, typed as one long line, and with it the outline has two questions.
tap(rid="jumpLatest"); still()
# Fourteen pieces are about twenty lines on this phone: well over the twelve that stay whole.
send("Please look at all of these for me", *[f" and number {i} is the backup of the blue drive from last week" for i in range(1, 15)])
# A question and reply taller than the screen are held at their start, so the table's end may be below it.
cmd("table"); wait(text="mail-2", timeout=60); still()
if not has(text="web-10"): tap(rid="jumpLatest"); still()
wait(text="web-10", timeout=20)
for _ in range(6):
    if has(contains="Show all"):
        break
    swipe()
print("on screen:", [(n.get("text") or "")[:60] for n in nodes() if n.get("text")], flush=True)
check("long_question_folds", has(contains="Show all · ") and has(contains=" lines"))
screenshot(f"{OUT}/reading1122-question.png")
tap(contains="Show all"); until(lambda: not has(contains="Show all · "), 15); still()
for _ in range(6):
    if has(text="Show less"):
        break
    swipe(up=True)
check("and_opens", has(text="Show less"))
# "Outline | Jump to latest" floats over the end of the list: a tap must not land on it.
for _ in range(4):
    less, over = find(text="Show less"), [n for n in (find(rid="jumpLatest"), find(rid="jumpOutline")) if n is not None]
    if less is None or not over or bounds(less)[3] < min(bounds(n)[1] for n in over):
        break
    x1, y1, x2, y2 = bounds(find(rid="conversation")); mid = (y1 + y2) // 2
    shell(f"input swipe {(x1 + x2) // 2} {mid + 120} {(x1 + x2) // 2} {mid - 120} 500"); still()
print("Show less at", less.get("bounds") if less is not None else None, "the buttons at", [n.get("bounds") for n in over], flush=True)
tap(text="Show less")
folded = until(lambda: has(contains="Show all · "), 15)
if not folded:
    print("on screen:", [((n.get("text") or "")[:60], n.get("bounds")) for n in nodes() if n.get("text")], flush=True)
check("and_folds_again", folded)
for _ in range(6):
    if has(rid="jumpOutline"):
        break
    swipe()
check("outline_beside_jump", has(rid="jumpOutline") and has(rid="jumpLatest") and has(text="Outline") and has(text="Jump to latest"))
screenshot(f"{OUT}/reading1122-jump.png")
tap(rid="jumpOutline"); wait(rid="outline", timeout=15)
check("outline_opens", has(contains="Upgrade the server please"))
shell("input keyevent KEYCODE_BACK"); wait(rid="outline", gone=True, timeout=15)

# 5. READ-15: the full-screen table.
if has(rid="jumpLatest"):
    tap(rid="jumpLatest"); still()
for _ in range(6):
    if has(rid="exploreTable"):
        break
    swipe()
tap(rid="exploreTable"); wait(rid="tableExplorer", timeout=15); still()
check("table_size_and_hint", has(text="5 rows · 6 columns") and has(text="Tap a heading to sort, a row to read it."))
check("no_filter_for_five_rows", not has(rid="tableFilter"))
check("fades_while_there_is_more", has(rid="tableFade"))
screenshot(f"{OUT}/reading1122-table.png")
tap(rid="exploreDone"); wait(rid="tableExplorer", gone=True, timeout=15)

# 6. Read now: the same chat opens at its end.
to_list(); tap(contains="Upgrade the server please"); wait(rid="conversation", timeout=20); still()
check("read_opens_at_its_end", until(lambda: has(contains="load balancer") or has(rid="exploreTable"), 20) and not has(rid="jumpLatest"))

# 7. A table opened while its reply is still being written stays open, with the row being read, as the reply ends.
send("How are they now")
NOW = ("| Host | CPU | Memory used | Disk used | Uptime | Notes |\\n|---|--:|---|--:|---|---|"
       + "".join(f"\\n| now-{i} | {i}% | 1.2 GB | 41% | 41d | nothing new to say about this one |" for i in range(1, 4)))
cmd(f"delta {NOW}"); wait(text="now-3", timeout=60); still()
# An older reply's table may be on the screen too: the lowest Explore is this one's.
x1, y1, x2, y2 = max((bounds(n) for n in nodes() if n.get("resource-id") == "exploreTable"), key=lambda b: b[1])
shell(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}"); wait(rid="tableExplorer", timeout=15); still()
tap(text="now-2"); wait(rid="record", timeout=15)
check("a_row_of_the_arriving_table", has(text="2 of 3"))
cmd(f"finish {NOW}")


def taken_over():
    """The saved reply is in the live one's place: the app has read the chat's messages since the end, and then, as it changes over, asks for the chat itself."""
    asked = [l.split()[3].split("?")[0] for l in lines()[lines().index(f"CMD finish {NOW}"):] if l.startswith("REQ ") and l.split()[2] == "GET"]
    read = next((i for i, p in enumerate(asked) if re.fullmatch(r"/api/sessions/[^/]+/messages", p)), None)
    return read is not None and any(re.fullmatch(r"/api/sessions/[^/]+", p) for p in asked[read:])


check("the_saved_reply_took_over", until(taken_over, 60)); still()
check("table_stays_as_its_reply_ends", has(rid="record") and has(text="2 of 3"))
screenshot(f"{OUT}/reading1122-table-stays.png")
tap(rid="recordBack"); wait(rid="tableExplorer", timeout=15)
tap(rid="exploreDone"); wait(rid="tableExplorer", gone=True, timeout=15)
check("and_the_reply_is_there", until(lambda: has(rid="answerMore") and has(text="now-3"), 30))

check("no_crash", app_crashes() == 0)
print(f"{sum(res)}/{len(res)} passed")
