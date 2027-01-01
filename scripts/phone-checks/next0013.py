#!/usr/bin/env python3
"""0.0.13 on the emulator: the reply on the screen goes on as the saved one when its task ends.

What a unit test can't show: a real finger, Android's own turning, text size and clipboard, and what Android hands to a screen reader. In each
look (as it is, 200% text, on its side, a tablet) a long reply is read in its middle as its task ends: nothing on the screen may move or change.
Then words chosen in it, Find, a table read full screen, a message that waited, and leaving in that moment.

Usage: next0013.py <fifo> <fake.log> <old.apk> <new.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
"""
import os
import re
import sys
import time

import quick1120 as q
from drive import adb, add_first_agent, app_crashes, bounds, clear_field, dump, find, has, nodes, screen_text, screenshot, shell, tap, type_text, wait
from quick1120 import OUT, PKG, away, check, hide_keyboard, launch, to_list

q.FIFO, q.LOG, OLD, NEW = sys.argv[1:5]
WIDE = ("| Host | Memory used | Disk used | Uptime | Notes |\n|---|---|--:|---|---|\n" +
        "\n".join(f"| host-{i:02d} | {i * 3} GB of 64 GB | {i}% | {i} days | checked by hand twice |" for i in range(1, 41)))
CODE = "```sh\nrsync -a /srv/old/ /srv/new/\ndu -sh /srv/new\nsystemctl restart smbd\necho finished\n```"


def reply(name):
    """A long one, each paragraph with words of its own."""
    notes = lambda a, b: "\n\n".join(f"Note {i} of {name}: this **folder** was counted twice, and both counts were the same in the end." for i in range(a, b))
    return "\n\n".join((f"Everything about {name}.", notes(1, 13), CODE, "## The folders", "| Folder | Size |\n|---|--:|\n| photos | 812 GB |\n| music | 96 GB |",
                          notes(13, 25), f"See https://example.com/{name} for more.", f"That is all about {name}."))


def until(ok, within=30):
    end = time.time() + within
    while time.time() < end:
        if ok(): return True
        time.sleep(0.5)
    return bool(ok())


def lines(start, part=""):
    return [l for l in open(q.LOG).read().splitlines() if l.startswith(start) and part in l]


def cmd(s):
    s = s.replace("\n", "\\n"); n = len(lines("CMD "))
    with open(q.FIFO, "w") as f: f.write(s + "\n")
    if not until(lambda: len(lines("CMD ")) > n): raise TimeoutError(f"the fake agent didn't take: {s[:60]}")


def send(words):
    n = q.runs(); tap(rid="composer"); type_text(words); hide_keyboard(); tap(rid="send")
    if not until(lambda: q.runs() > n): raise TimeoutError("the task never started")


def writes(words):
    """The agent writes it in some pieces, cut between two blocks."""
    parts = words.split("\n\n")
    for i in range(0, len(parts), 6): cmd("delta " + "\n\n".join(parts[i:i + 6]) + "\n\n"); time.sleep(0.4)


def new_task(name, text):
    to_list(); tap(rid="newChat"); wait(rid="composer", timeout=20); send(f"ask {name}"); writes(text); time.sleep(2)


def drag(share):
    """Moves the chat by that share of its height, slowly enough not to fling. Below 0: towards the end."""
    x1, y1, x2, y2 = bounds(find(rid="conversation")); h = y2 - y1; mid = (y1 + y2) // 2; half = int(abs(share) * h / 2)
    a, b = (mid - half, mid + half) if share > 0 else (mid + half, mid - half)
    shell(f"input swipe {(x1 + x2) // 2} {a} {(x1 + x2) // 2} {b} 900"); time.sleep(1.5)


def in_chat(root=None):
    """What Android gives a screen reader of the conversation, in its order: each text or name, where it is, and whether it can be tapped."""
    talk = find(rid="conversation", root=root)
    return [] if talk is None else [(n.get("text") or n.get("content-desc"), n.get("bounds"), n.get("clickable")) for n in talk.iter("node") if n.get("text") or n.get("content-desc")]


def still():
    before = None
    for _ in range(25):
        now = in_chat()
        if now and now == before: return now
        before = now; time.sleep(0.4)
    return now


def saved(name):
    """The agent's history was read after the end, and the screen had time to show it."""
    n = len(lines("REQ ", "/messages")); cmd("finish " + reply(name))
    until(lambda: len(lines("REQ ", "/messages")) > n); time.sleep(4)


def moved(was, now):
    return [(a, b) for a, b in zip(was, now) if a != b][:2] or (len(was), len(now))


def to_the_end():
    for _ in range(3):
        if not has(rid="jumpLatest"): break
        tap(rid="jumpLatest"); time.sleep(2)
    return still()


def in_one_look(name, look="", back=""):
    """Read in its middle as it ends; then its end, as it went on and as it is made anew by coming back to the chat. [look], [back]: the phone set so, and
    as it was again, which is how the chat is found in the list."""
    if look: shell(look); time.sleep(4); launch()
    new_task(name, reply(name)); to_the_end(); drag(0.6); drag(0.6)
    was = still(); check(f"{name}_in_its_middle", any("Note" in w for w, _, _ in was), was[:3]); screenshot(f"{OUT}/n0013-{name}-before.png")
    saved(name); now = still(); screenshot(f"{OUT}/n0013-{name}-after.png")
    check(f"{name}_nothing_moved_or_changed", was == now, moved(was, now))
    texts = [w for w, _, _ in now]
    check(f"{name}_each_text_once", len({w for w in texts if "Note" in w}) == len([w for w in texts if "Note" in w]), texts)
    went_on = to_the_end(); check(f"{name}_its_end_is_there", any(f"That is all about {name}." in w for w, _, _ in went_on), went_on[-4:])
    if back: shell(back); time.sleep(4); launch()
    to_list(); tap(contains=f"ask {name}"); wait(rid="conversation", timeout=20); time.sleep(3)
    if look: shell(look); time.sleep(4); launch()
    anew = to_the_end(); check(f"{name}_the_same_as_made_anew", went_on == anew, moved(went_on, anew))


def pasted():
    """What Android's clipboard holds, by way of the message box, which is empty again after."""
    until(lambda: "ClipboardOverlay" not in shell("dumpsys window windows"), 30)  # Android's own card about it lies over the box
    tap(rid="composer"); time.sleep(1); shell("input keyevent KEYCODE_PASTE"); time.sleep(1.5)
    box = find(rid="composer"); got = box.get("text") if box is not None else ""
    clear_field(); hide_keyboard(); return got


def chosen_words():
    new_task("words", reply("words")); to_the_end(); drag(0.6)
    root = dump(); n = next(n for n in nodes(root) if (n.get("text") or "").startswith("Note 2") and "of words" in n.get("text") and n.get("text").endswith("end."))
    x1, y1, _, _ = bounds(n); shell(f"input swipe {x1 + 40} {y1 + 28} {x1 + 40} {y1 + 28} 900"); time.sleep(1.5)
    screenshot(f"{OUT}/n0013-chosen-before.png"); saved("words"); screenshot(f"{OUT}/n0013-chosen-after.png")
    shell("input keycombination KEYCODE_CTRL_LEFT KEYCODE_C"); time.sleep(1); got = pasted()
    check("words_chosen_as_it_ends_are_copied", got == "Note", repr(got))


def found_words():
    new_task("search", reply("search")); tap(rid="openFind"); wait(rid="chatFind", timeout=20); tap(rid="chatFind"); type_text("Note 9 of")
    wait(rid="foundMatch", timeout=20); hide_keyboard(); tap(rid="foundMatch"); wait(rid="findText", timeout=20); hide_keyboard(); time.sleep(2)
    spot = lambda: next((b for w, b, _ in still() if w.startswith("Note 9 of")), None); was = spot(); said = find(rid="findWords")
    check("find_goes_to_it_while_it_is_written", was is not None and said is not None, said is not None and said.get("text"))
    saved("search"); now = spot(); after = find(rid="findWords")
    check("find_stays_at_it_as_it_ends", was == now and has(rid="findText"), (was, now))
    check("and_still_counts_it", after is not None and "1 " in (after.get("text") or after.get("content-desc") or ""), after is not None and after.get("text"))
    tap(rid="findClose"); time.sleep(1); check("find_closed_it_is_there_still", spot() is not None)


def table_rows():
    return [(n.get("text"), n.get("bounds")) for n in nodes() if re.fullmatch(r"host-\d\d", n.get("text") or "")]


def to_explore():
    """Up from the end until the table's Explore is clear of the edges and of Jump to latest: Android gives only the part of it that shows."""
    to_the_end()
    for _ in range(12):
        at = find(rid="exploreTable"); _, top, _, low = bounds(find(rid="conversation"))
        if at is not None and has(rid="jumpLatest") and bounds(at)[1] > top + 60 and bounds(at)[3] < low - 300: return print("Explore is at", at.get("bounds"), flush=True)
        drag(0.3)
    raise TimeoutError("Explore never came clear")


def full_screen():
    # With words after the table: a reader at the very end goes on with the end, and Explore would go up with it from under the finger.
    text = "The hosts.\n\n" + WIDE + "\n\n" + "\n\n".join(f"Host note {i}: it was looked at twice, and all was well both times." for i in range(1, 13)) + "\n\nThat is all."
    new_task("hosts", text)
    to_explore()
    tap(rid="exploreTable"); wait(rid="tableExplorer", timeout=20); time.sleep(2)
    shell("input swipe 540 1700 540 900 900"); time.sleep(2); was = table_rows()
    n = len(lines("REQ ", "/messages")); cmd("finish " + text); until(lambda: len(lines("REQ ", "/messages")) > n); time.sleep(4)
    now = table_rows(); check("a_table_read_as_its_reply_ends_stays", len(was) > 3 and was == now and was[0][0] != "host-01", moved(was, now)); screenshot(f"{OUT}/n0013-table.png")
    tap(rid="exploreDone"); wait(rid="composer", timeout=20)
    # Opened in the moment after the end.
    send("ask hosts again"); writes(text); time.sleep(2)
    to_explore()
    at = find(rid="exploreTable"); x1, y1, x2, y2 = bounds(at); cmd("finish " + text); shell(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
    # A tap in the very moment of the end can go unheard, in 0.0.12 as well: then a second one, as a person would.
    if not until(lambda: has(rid="tableExplorer"), 4): print("the first tap went unheard", flush=True); tap(rid="exploreTable")
    wait(rid="tableExplorer", timeout=20); shell("input swipe 540 1700 540 900 900"); time.sleep(1); was = table_rows(); time.sleep(6); now = table_rows()
    check("and_one_opened_right_after_the_end", len(was) > 3 and was == now and was[0][0] != "host-01", moved(was, now))
    tap(rid="exploreDone"); wait(rid="composer", timeout=20)


def a_message_that_waited():
    new_task("queue", reply("queue")); n = q.runs()
    tap(rid="composer"); type_text("then the next one"); hide_keyboard()
    tap(contains="When it's done"); time.sleep(1); tap(rid="send"); wait(rid="queuedChip", timeout=20); time.sleep(1)
    to_the_end(); drag(0.6); was = still()
    low = lambda: bounds(find(rid="conversation"))[3]; edge = low()
    saved("queue"); check("it_goes_out_as_the_task_ends", until(lambda: q.runs() == n + 1) and len(lines("RUN ")) == n + 1, q.runs() - n)
    now = still(); by = low() - edge # the box is lower without the waiting message, and the chat stands on it
    where = lambda l: {w: tuple(map(int, re.findall(r"-?\d+", b))) for w, b, _ in l if "of queue: " in w}
    a, b = where(was), where(now); both = [w for w in a if w in b and a[w][1] > 400 and b[w][3] < edge]
    check("what_is_read_stays_with_the_next_task_under_it", both and all(abs(b[w][3] - a[w][3] - by) <= 2 for w in both), [(a[w], b[w], by) for w in both][:3])
    cmd("finish Done with the next one."); time.sleep(3)
    end = to_the_end(); check("and_the_next_reply_is_there_once", sum("Done with the next one." in w for w, _, _ in end) == 1, end[-4:])


def left_in_that_moment():
    new_task("leave", reply("leave")); to_the_end(); drag(0.6); was = still()
    cmd("finish " + reply("leave")); away(); time.sleep(4); launch(); hide_keyboard(); now = still() # Android opens the keyboard again, and the chat stands on it
    check("back_after_leaving_as_it_ended", [w for w in was if "Note" in w[0]] == [w for w in now if "Note" in w[0]], moved(was, now))
    end = to_the_end(); check("its_end_once", sum("That is all about leave." in w for w, _, _ in end) == 1, end[-4:])


adb("uninstall", PKG, check=False)
adb("install", "-r", OLD)
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
launch(); add_first_agent()
new_task("before", reply("before")); saved("before"); away()
print(adb("install", "-r", NEW).strip().splitlines()[-1]); v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
check("updated", os.environ["WANT"] in v, v)
launch()
if not has(rid="composer"): tap(contains="ask before")
wait(rid="conversation", timeout=20); end = to_the_end(); check("the_old_versions_chat_is_there", any("That is all about before." in w for w, _, _ in end), screen_text())
print("a screen reader on this phone:", shell("pm list packages | grep -iE 'talkback|accessibility.suite'").strip() or "none", flush=True)
in_one_look("plain")
for name, look, back in (("large", "settings put system font_scale 2.0", "settings put system font_scale 1.0"),
                         ("sideways", "wm size 2400x1080", "wm size reset"),
                         ("tablet", "wm size 1920x1200; wm density 240", "wm size reset; wm density reset")):
    try: in_one_look(name, look, back)
    finally: shell(back); time.sleep(4)
launch()
chosen_words()
found_words()
full_screen()
a_message_that_waited()
left_in_that_moment()
check("no_crash", app_crashes() == 0)
print(f"{sum(q.res)}/{len(q.res)} passed")
