#!/usr/bin/env python3
"""Writing a message.
WRITE-1: Send and voice stand still, Stop has the place of +. WRITE-2: now or later, one row, and what the version before had waiting keeps its rule.
WRITE-6: the large box sends, and its title says where to; with an approval waiting the first tap only makes room to see it.
WRITE-3: a thinking level stays in its chat. WRITE-4: the models used last, one tap; whose chat it is, and whom else to ask.
What it can't prove: the moment a task ends under a finger (ComposerControlsTest does), and what TalkBack says of the clock (WriteLaterTest does).

Usage: write1125.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642 and 8643; WANT = the new version's name)
"""
import os
import sys
import time

from drive import SECOND_FAKE_URL, add_first_agent, fill_agent, adb, app_crashes, bounds, clear_field, find, has, nodes, open_agents, screen_text, screenshot, shell, tap, type_text, wait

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


def lines():
    return open(LOG).read().splitlines()


def sent(what):
    """What the agent got: ADDED (to a task), CHOICE (an approval's) or CHOSE (a message's model and level)."""
    return [l.split(f" {what} ", 1)[1].strip() for l in lines() if l.startswith("REQ ") and f" {what} " in l]


def runs():
    return sum(l.startswith("RUN ") for l in lines())


def until(cond, timeout=20):
    end = time.time() + timeout
    while time.time() < end:
        if cond(): return True
        time.sleep(0.5)
    return cond()


def seen(timeout=20, **k):
    try:
        wait(timeout=timeout, **k); return True
    except TimeoutError:
        return False


def keyboard():
    return "mInputShown=true" in shell("dumpsys input_method")


def hide_keyboard():
    if until(keyboard, 2):
        shell("input keyevent KEYCODE_BACK"); until(lambda: not keyboard(), 8)  # not Escape: Android 16 keeps it up on that


def to_list():
    hide_keyboard()
    for _ in range(8):
        if has(rid="newChat"): return
        shell("input keyevent KEYCODE_BACK"); until(lambda: has(rid="newChat"), 3)
    launch()


def new_chat():
    to_list(); tap(rid="newChat"); wait(rid="composer", timeout=20)


def box():
    n = find(rid="composer")
    return (n.get("text") or "") if n is not None else ""


SAID = {"mic": "Voice input", "attach": "Attach"}  # these two have no tag: by what they are called


def control(rid):
    return next((n for n in nodes() if (n.get("content-desc") == SAID[rid] if rid in SAID else n.get("resource-id") == rid)), None)


def at(rid):
    """Where it stands, once it stands still."""
    seen_at = []
    def same():
        n = control(rid); seen_at.append(bounds(n) if n is not None else None)
        return len(seen_at) > 1 and seen_at[-1] is not None and seen_at[-1] == seen_at[-2]
    until(same); return seen_at[-1]


def write(words):
    tap(rid="composer"); type_text(words)


def ask(words):
    n = runs(); write(words); tap(rid="send"); until(lambda: runs() > n); wait(rid="stop", timeout=20); hide_keyboard()


def chose():
    """The model and the thinking level the last message asked for."""
    return sent("CHOSE")[-1].split()


def title(words):
    return until(lambda: (find(rid="deskTitle") is not None and find(rid="deskTitle").get("text") == words))


def finish(words="Done."):
    cmd("finish " + words); wait(rid="stop", gone=True, timeout=30)


def picker():
    hide_keyboard(); tap(rid="picker"); wait(text="ALL MODELS", timeout=20); time.sleep(1)  # the sheet slides up


adb("uninstall", PKG, check=False)
adb("install", "-r", OLD)
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
shell("settings put system font_scale 1.0"); shell("wm density reset")
launch(); add_first_agent()

# ---- what the old version has waiting for a task that succeeds, the update between ----
tap(rid="newChat"); wait(rid="composer", timeout=20)
ask("update the web server"); cmd("tool apt update"); wait(contains="apt update", timeout=20)
write("then restart nginx"); hide_keyboard()
tap(text="If it succeeds")
tap(rid="send"); wait(rid="queuedChip", timeout=15)
print(adb("install", "-r", NEW).strip().splitlines()[-1])
v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
check("updated", os.environ["WANT"] in v, v)
launch(); to_list(); tap(contains="update the web server"); wait(rid="composer", timeout=30)
check("still_waits_after_the_update", seen(contains="If it succeeds: then restart nginx"), screen_text()[-8:]); hide_keyboard()
n = runs(); cmd("fail HTTP 500: upstream exploded"); wait(rid="heldCard", timeout=60); time.sleep(3)
check("and_keeps_its_rule", runs() == n and has(contains="the task didn't succeed") and not has(contains="clean"), runs() - n)

# ---- WRITE-1: Send and voice in one place in all four states, Stop where + was ----
new_chat(); hide_keyboard()
send, mic, plus = at("send"), at("mic"), at("attach")
check("nothing_written_send_is_there", send is not None and mic is not None and plus is not None, (send, mic, plus))
write("check the disks"); hide_keyboard(); places = {"written": (at("send"), at("mic"))}
n = runs(); tap(rid="send"); until(lambda: runs() > n); wait(rid="stop", timeout=20); hide_keyboard(); cmd("tool df -h"); wait(contains="df -h", timeout=20)
places["task_runs"] = (at("send"), at("mic")); stop = at("stop")
write("and the backups"); hide_keyboard(); places["task_runs_written"] = (at("send"), at("mic")); screenshot(f"{OUT}/w1125-task.png")
check("send_and_mic_never_move", all(p == (send, mic) for p in places.values()), (send, mic, places))
check("stop_where_plus_was", stop is not None and abs((stop[0] + stop[2]) - (plus[0] + plus[2])) <= 4 and control("attach") is None, (stop, plus))

# ---- WRITE-2: one row, and every send goes back to now ----
check("one_row_of_three", all(has(text=t) for t in ("Add now", "When it's done", "If it succeeds")) and not has(contains="clean"))
r, a = runs(), len(sent("ADDED")); tap(text="When it's done"); screenshot(f"{OUT}/w1125-later.png"); tap(rid="send"); wait(rid="queuedChip", timeout=15)
check("waits_for_the_end", has(contains="When it's done: and the backups") and runs() == r and len(sent("ADDED")) == a)
write("also the logs"); hide_keyboard(); check("with_something_waiting", has(text="Add now") and has(text="Add to what's waiting") and not has(text="If it succeeds"))
tap(rid="send"); check("back_to_now", until(lambda: len(sent("ADDED")) == a + 1) and "also the logs" in sent("ADDED")[-1], sent("ADDED")[a:])
cmd("toolok"); cmd("finish Disks are fine."); check("goes_when_it_is_done", until(lambda: runs() == r + 1, 60)); wait(rid="stop", timeout=20)
tap(rid="stop"); check("stop_stops", until(lambda: any("/stop" in l for l in lines()[-30:]))); wait(rid="stop", gone=True, timeout=60)

# ---- WRITE-6: sent from the large box ----
new_chat(); write("look at the mail"); hide_keyboard(); tap(rid="deskGrip"); wait(rid="deskTitle"); hide_keyboard()
check("says_where_it_goes", title("Message to Local"), screen_text()[-8:]); check("all_buttons_there", all(control(k) is not None for k in ("send", "mic", "attach"))); screenshot(f"{OUT}/w1125-half.png")
tap(rid="writingClosed"); check("the_arrow_keeps_the_words", until(lambda: not has(rid="deskTitle")) and box() == "look at the mail", box())
tap(rid="deskGrip"); wait(rid="deskTitle"); hide_keyboard(); shell("input keyevent KEYCODE_BACK"); check("so_does_back", until(lambda: not has(rid="deskTitle")) and box() == "look at the mail" and has(rid="picker"), box())
tap(rid="deskGrip"); wait(rid="deskTitle"); time.sleep(1); n = runs(); tap(rid="send"); check("sends_once_and_makes_room", until(lambda: runs() == n + 1) and until(lambda: not has(rid="deskTitle")), runs() - n)
wait(rid="stop", timeout=20); hide_keyboard(); cmd("tool ls mail"); wait(contains="ls mail", timeout=20)
write("only the new ones"); hide_keyboard(); tap(rid="deskGrip"); wait(rid="deskTitle"); check("adds_to_the_task", title("Adds to the running task"), screen_text()[-8:])
hide_keyboard(); tap(rid="deskGrip"); check("full", until(lambda: has(rid="writingHalf"))); hide_keyboard()
a, n = len(sent("ADDED")), runs(); cmd("approval sudo reboot"); check("said_at_full", seen(rid="deskWaiting", timeout=30)); screenshot(f"{OUT}/w1125-full-waiting.png")
tap(rid="send"); check("first_only_seen", until(lambda: has(rid="writingClosed")) and box() == "only the new ones", box()); time.sleep(2)
tap(rid="send"); time.sleep(3); check("nothing_goes_past_it", len(sent("ADDED")) == a and runs() == n and box() == "only the new ones", (sent("ADDED")[a:], runs() - n))
tap(rid="writingClosed"); until(lambda: not has(rid="deskTitle")); hide_keyboard(); c = len(sent("CHOICE")); tap(rid="choice-deny"); check("deny_in_one_tap", until(lambda: sent("CHOICE")[c:] == ["deny"]), sent("CHOICE")[c:])
wait(rid="approvalCard", gone=True, timeout=20); tap(rid="composer"); clear_field(); hide_keyboard(); cmd("toolok"); finish()

# ---- WRITE-3: a level stays in its chat ----
new_chat(); picker(); tap(contains="claude-sonnet-5-5 · Default"); tap(text="High"); time.sleep(0.5); tap(text="Done"); time.sleep(1)
check("the_bar_says_it", has(contains="High")); ask("one hard question"); check("goes_with_it", chose()[1] == "high", chose()); finish("A hard answer.")
new_chat(); hide_keyboard(); check("a_new_chat_starts_without", not has(contains="High")); ask("an easy question"); check("goes_without", chose()[1] == "-", chose()); finish("An easy answer.")
to_list(); shell(f"am force-stop {PKG}"); launch(); to_list(); tap(contains="one hard question"); wait(rid="composer", timeout=30); hide_keyboard()
check("the_first_one_has_it_after_a_restart", seen(contains="High")); ask("and more"); check("and_sends_it", chose()[1] == "high", chose()); finish("More.")

# ---- WRITE-4: used last, one tap; the other agents at the bottom ----
to_list(); open_agents(); tap(rid="addAgent"); fill_agent("Cloud", SECOND_FAKE_URL); tap(rid="saveAgent"); wait(rid="saveAgent", gone=True, timeout=30)
to_list(); tap(contains="an easy question"); wait(rid="composer", timeout=30); picker(); screenshot(f"{OUT}/w1125-picker.png")
check("title_and_recent", has(text="Model for this chat") and has(text="RECENT") and has(text="claude-sonnet-5-5 · High"), screen_text())
check("whose_chat_and_whom_else", has(text="This chat is with Local.") and has(text="Ask Cloud instead"), screen_text())
tap(text="claude-haiku-5-5"); time.sleep(1.5); check("a_row_below_keeps_it_open", has(text="ALL MODELS") and has(text="Done"))
tap(text="claude-sonnet-5-5 · High"); check("one_tap_closes", until(lambda: not has(text="ALL MODELS") and has(rid="picker"))); check("both_in_the_bar", has(contains="sonnet-5-5") and has(contains="High"))
ask("once more"); check("both_are_sent", "sonnet-5-5" in chose()[0] and chose()[1] == "high", chose()); finish("Once more.")
picker(); tap(text="Ask Cloud instead"); tap(text="Put it in the box", timeout=20); check("a_new_chat_with_the_other", seen(contains="Cloud is ready") and "once more" in box(), box()); picker(); check("there_the_agents_first", has(text="AGENT") and not has(contains="This chat is with"))
shell("input keyevent KEYCODE_BACK"); wait(rid="picker", timeout=15)

# ---- 200% text at 320 dp ----
to_list(); size = shell("wm size").strip().splitlines()[-1].split()[-1].split("x"); shell("settings put system font_scale 2.0"); shell(f"wm density {int(size[0]) * 160 // 320}"); time.sleep(3)
launch(); to_list(); tap(contains="an easy question"); wait(rid="composer", timeout=30); hide_keyboard()
def inside(rid):
    b = at(rid); return b is not None and b[0] >= 0 and b[2] <= int(size[0]) and b[3] <= int(size[1]) and min(b[2] - b[0], b[3] - b[1]) >= int(size[0]) * 47 // 320
idle = at("send"), at("mic"); check("large_idle", all(inside(r) for r in ("send", "mic", "attach")), idle)
ask("large words"); cmd("tool df -h"); time.sleep(2); write("later"); hide_keyboard(); screenshot(f"{OUT}/w1125-large.png")
check("large_task", all(inside(r) for r in ("send", "mic", "stop")), (at("send"), at("mic"), at("stop"))); check("large_nothing_moved", (at("send"), at("mic")) == idle, (idle, at("send"), at("mic")))
tap(text="If it succeeds"); tap(rid="send"); check("large_waits", seen(rid="queuedChip")); r = runs(); cmd("toolok"); cmd("finish Fine."); check("large_goes", until(lambda: runs() == r + 1, 60)); finish()
hide_keyboard(); tap(rid="picker"); wait(text="Done", timeout=20); time.sleep(1); screenshot(f"{OUT}/w1125-large-picker.png")  # "ALL MODELS" is further down the list at this size
x1, y1, x2, y2 = bounds(wait(text="Model for this chat")); mid, top = (x1 + x2) // 2, y2 + (y2 - y1)
for _ in range(10):
    if has(text="ALL MODELS"): break
    shell(f"input swipe {mid} {top + 250} {mid} {top} 500"); time.sleep(0.8)
check("large_all_models_can_be_reached", has(text="ALL MODELS"), screen_text())
tap(text="Done"); check("large_done_can_be_reached", until(lambda: not has(text="Done") and has(rid="picker")))
shell("settings put system font_scale 1.0"); shell("wm density reset")

check("no_crash", app_crashes() == 0)
print(f"{sum(res)}/{len(res)} passed")
