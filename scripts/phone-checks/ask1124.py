#!/usr/bin/env python3
"""Failed tasks, questions and the message box. A task that failed after two finished steps says so, and "Continue from here" fills the box
and sends nothing; one that failed with none is sent again. While a question waits an empty box is its answer; half a sentence for the task
stays where it is and is never an answer; a question opens no keyboard; while an approval waits nothing goes out of the box, Stop and Deny work.

What was sent is read from the fake agent's log (ANSWER, ADDED, CHOICE).

Usage: ask1124.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
"""
import os
import sys
import time

from drive import add_first_agent, adb, app_crashes, clear_field, find, has, screenshot, shell, tap, type_text, wait

FIFO, LOG, OLD, NEW = sys.argv[1:5]
PKG = "app.talaria.staging"
OUT = os.environ.get("OUT", ".")
CONTINUE = "Please continue from where you stopped."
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
    """What the agent got: ANSWER (a question's), ADDED (to a task) or CHOICE (an approval's)."""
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
    time.sleep(1)
    if "mInputShown=true" in shell("dumpsys input_method"):
        shell("input keyevent KEYCODE_ESCAPE"); end = time.time() + 5
        while "mInputShown=true" in shell("dumpsys input_method") and time.time() < end: time.sleep(0.5)
        if "mInputShown=true" in shell("dumpsys input_method"):  # Android 16 keeps it up on Escape: Back takes it away first
            shell("input keyevent KEYCODE_BACK"); time.sleep(1)


def box():
    n = find(rid="composer")
    return (n.get("text") or "") if n is not None else ""


def ask(text):
    n = runs(); tap(rid="composer"); type_text(text); tap(rid="send")
    until(lambda: runs() > n); hide_keyboard()
    if has(contains="send you notifications"): tap(text="Allow"); time.sleep(1)


def step(words):
    cmd("tool " + words); wait(contains=words, timeout=20); cmd("toolok")


def question(words):
    """A step goes before it: the fake agent names a question after its last step, and one with the name of an answered one counts as answered."""
    cmd("tool look"); cmd("toolok"); cmd("question " + words)


def went(since):
    """Nothing but [since] has gone to the agent."""
    time.sleep(3); return (len(sent("ANSWER")), len(sent("ADDED")), runs()) == since


adb("uninstall", PKG, check=False)
adb("install", "-r", OLD)
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
launch()
add_first_agent()
print(adb("install", "-r", NEW).strip().splitlines()[-1])
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
check("updated", os.environ["WANT"] in v, v)
launch(); wait(rid="newChat", timeout=30)
tap(rid="newChat"); wait(rid="composer", timeout=20)

# ---- no step finished: sent again as before ----
ask("count the photos"); cmd("fail HTTP 503: Service unavailable."); wait(text="Send again", timeout=30)
check("nothing_counted_without_steps", not has(text="Continue from here"))
n = runs(); tap(text="Send again"); check("sent_again_once", until(lambda: runs() == n + 1) and "count the photos" in [l for l in lines() if l.startswith("RUN ")][-1])
cmd("finish There are 40."); wait(contains="There are 40.", timeout=30)
tap(contains="Back to chats"); wait(rid="newChat", timeout=20); tap(rid="newChat"); wait(rid="composer", timeout=20)  # its own chat: the card above would stay in sight

# ---- two steps finished, a third at work, then it fails ----
ask("move the photos"); step("cp one"); step("cp two"); cmd("tool cp three"); wait(contains="cp three", timeout=20)
cmd("fail HTTP 503: Service unavailable."); wait(rid="errorCard", timeout=30)
check("counts_what_was_done", seen(contains="2 steps were finished before this. They aren't undone."))
check("one_button_and_no_send_again", seen(text="Continue from here") and not has(text="Send again")); screenshot(f"{OUT}/k1124-continue.png")
n = runs(); tap(text="Continue from here")
check("button_fills_the_box", until(lambda: CONTINUE in box()), box())
hide_keyboard(); time.sleep(3); check("and_sends_nothing", runs() == n and not sent("ADDED"), runs() - n)
tap(rid="composer"); clear_field(); check("the_box_can_be_emptied", until(lambda: has(rid="composer") and box() == ""), box())  # not a word of it left
ask("count them again"); wait(rid="stop", timeout=20)

# ---- an empty box is the answer ----
a = len(sent("ANSWER")); n = runs()
question("Which disk is it?"); wait(rid="questionCard", timeout=30); time.sleep(3)  # the cursor is still in the box, the keyboard was put away
check("a_question_opens_no_keyboard", not keyboard()); hide_keyboard()
check("the_box_is_the_answer", seen(contains="Or type your own answer") and not has(contains="Answer in my own words"))
check("skip_is_a_quiet_line", seen(text="Skip, let Local decide")); screenshot(f"{OUT}/k1124-question.png")
tap(rid="composer"); type_text("the blue one"); check("says_whose_it_is", seen(contains="Your answer")); screenshot(f"{OUT}/k1124-answer.png")
tap(rid="send"); check("answer_read_back", until(lambda: len(sent("ANSWER")) == a + 1) and "the blue one" in sent("ANSWER")[-1], sent("ANSWER")[a:])
check("not_added_nor_a_task", not sent("ADDED") and runs() == n); wait(rid="questionCard", gone=True, timeout=20)

# ---- the keyboard is up, the box empty: what is typed goes on, as the answer ----
time.sleep(1); hide_keyboard(); tap(rid="composer"); until(keyboard); a = len(sent("ANSWER")); question("Which room is it?"); wait(rid="questionCard", timeout=30); time.sleep(2)
check("a_keyboard_that_is_up_stays_up", keyboard()); type_text("the kitchen"); check("typing_goes_on", until(lambda: "the kitchen" in box()), box())
tap(rid="send"); check("as_the_answer", until(lambda: len(sent("ANSWER")) == a + 1) and "the kitchen" in sent("ANSWER")[-1], sent("ANSWER")[a:]); wait(rid="questionCard", gone=True, timeout=20)

# ---- half a sentence is there when it comes ----
time.sleep(1); tap(rid="composer"); type_text("and check the"); question("Which folder is it?"); wait(rid="questionCard", timeout=30); hide_keyboard()
since = (len(sent("ANSWER")), len(sent("ADDED")), runs())
check("half_a_sentence_stays", box() == "and check the" and not has(contains="Or type your own answer"), box()); screenshot(f"{OUT}/k1124-half.png")
tap(rid="send"); check("and_is_no_answer", went(since) and box() == "and check the", box())
tap(rid="ownWords"); check("a_tap_gives_the_box_to_it", seen(contains="Or type your own answer") and "and check the" not in box(), box())
tap(rid="composer"); type_text("neither"); tap(rid="send")
check("only_the_answer_went", until(lambda: len(sent("ANSWER")) == since[0] + 1) and "neither" in sent("ANSWER")[-1] and len(sent("ADDED")) == since[1], sent("ANSWER")[-1:])
check("the_sentence_is_back", until(lambda: box() == "and check the"), box())
hide_keyboard(); time.sleep(1); check("no_sent_answer_comes_back", not has(contains="Your answer wasn't confirmed"))

# ---- an approval: the box waits, Stop and Deny don't ----
hide_keyboard(); cmd("approval sudo reboot"); wait(rid="approvalCard", timeout=30); time.sleep(1)
since = (len(sent("ANSWER")), len(sent("ADDED")), runs()); screenshot(f"{OUT}/k1124-approval-words.png")
check("stop_beside_the_words", has(rid="stop") and has(rid="send"))
tap(rid="send"); check("nothing_goes_past_an_approval", went(since) and box() == "and check the", box())
tap(rid="composer"); clear_field(); check("the_empty_box_says_why", seen(contains="Answer Local first")); hide_keyboard(); screenshot(f"{OUT}/k1124-approval.png")
c = len(sent("CHOICE")); tap(rid="choice-deny"); check("deny_in_one_tap", until(lambda: sent("CHOICE")[c:] == ["deny"]), sent("CHOICE")[c:])
wait(rid="approvalCard", gone=True, timeout=20)
n = sum(" POST " in l and "/stop " in l for l in lines()); cmd("approval sudo reboot now"); wait(rid="approvalCard", timeout=30); time.sleep(1); tap(rid="stop")
check("stop_works_meanwhile", until(lambda: sum(" POST " in l and "/stop " in l for l in lines()) == n + 1))
time.sleep(2); check("no_crash", app_crashes() == 0)
print(f"{sum(res)}/{len(res)} passed")
