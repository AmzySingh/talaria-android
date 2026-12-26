#!/usr/bin/env python3
""""New chat with ..." on the held app icon, and a question answered from its notice.

Shortcuts are read with `dumpsys shortcut` and started as the launcher does. Notices are used in the notification shade itself.
Hardest here, as nothing else can show it: Android's own buttons and Reply box, a locked phone, and an approval's notice.

Usage: quick1120.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
"""
import os
import re
import sys
import time

from drive import app_crashes, adb, find, has, open_app_settings, screenshot, shell, tap, type_text, wait, add_first_agent

PKG = "app.talaria.staging"
OUT = os.environ.get("OUT", ".")
PIN = "1234"
res = []
ASIDE = []  # the keys of what stop_the_clock put aside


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
    return sum(1 for l in open(LOG).read().splitlines() if l.startswith("REQ ") and " POST " in l and part in l)


def answer():
    """The last answer to a question, as the agent got it."""
    got = [l for l in open(LOG).read().splitlines() if l.startswith("REQ ") and " ANSWER " in l]
    return got[-1].split(" ANSWER ", 1)[1] if got else ""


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


def ongoing(block):
    """The quiet notice of a running task (as notify132.py): Android 16 writes the flags in words, earlier ones as a number."""
    n = re.search(r"^\s*flags=0x([0-9a-fA-F]+)\s*$", block, re.M)
    return int(n.group(1), 16) & 2 != 0 if n else re.search(r"^\s*flags=\S*ONGOING_EVENT", block, re.M) is not None


def notices():
    """The app's notices: [(title, text, [buttons])], as Android has them. Not the quiet one of a running task: while the task
    waits for an answer it has the same title as the question's, and its own Stop."""
    found = []
    for block in shell("dumpsys notification --noredact").split("NotificationRecord(")[1:]:
        package = re.search(r"\bpkg=(\S+)", block.split("\n", 1)[0])
        if not package or package.group(1) != PKG or ongoing(block):
            continue
        title = re.search(r"android\.title=\w+ \((.*)\)\s*$", block, re.M)
        text = re.search(r"android\.text=\w+ \((.*)\)\s*$", block, re.M)
        buttons = re.findall(r'^\s*\[\d+\] "(.*?)" -> ', block, re.M)
        found.append((title.group(1) if title else "", text.group(1) if text else "", buttons))
    return found


def said(part, timeout=15):
    """The notice whose title or text holds [part], or None. What an earlier step left up would do too: see asks()."""
    end = time.time() + timeout
    while time.time() < end:
        for n in notices():
            if part in n[0] or part in n[1]:
                return n
        time.sleep(0.7)
    return None


def gone(part, timeout=15):
    """Whether no notice holds [part] any more."""
    end = time.time() + timeout
    while time.time() < end:
        if not any(part in n[0] or part in n[1] for n in notices()):
            return True
        time.sleep(0.7)
    return False


def asks(command="clarify"):
    """The agent asks. Each has a number of its own (the fake counts them by its steps): the same one is never said twice."""
    cmd("tool uptime"); cmd("toolok"); cmd(command)


def reply(words, shot=None):
    """Types [words] in Android's own Reply box and sends them. Whether the box was there."""
    if not shade("Reply"):
        return False
    tap(text="Reply"); time.sleep(1); type_text(words)
    if shot:
        screenshot(shot)
    if has(contains="Send"): tap(contains="Send")
    else: shell("input keyevent KEYCODE_ENTER")
    return True


def stop_the_clock():
    """The running task's quiet notice counts the seconds, and Android can't read a screen that never stands still: it is put
    aside (Android's own snooze). The question's notice is another one and stays."""
    for block in shell("dumpsys notification --noredact").split("NotificationRecord(")[1:]:
        package = re.search(r"\bpkg=(\S+)", block.split("\n", 1)[0])
        key = re.search(r"\bkey=([^\s:]+)", block)
        if package and package.group(1) == PKG and ongoing(block) and key:
            ASIDE.append(key.group(1))
            print("put aside:", (shell(f"cmd notification snooze --for 1200000 '{key.group(1)}' 2>&1") or "").strip()[:200], flush=True)


def shade(button):
    """Open the notification shade with [button] in sight: the notice is opened out if it isn't."""
    stop_the_clock()
    shell("cmd statusbar expand-notifications"); time.sleep(2)
    if not has(text=button) and has(contains="Expand"):
        tap(contains="Expand"); time.sleep(1)
    return has(text=button)


def closed_shade():
    shell("cmd statusbar collapse"); time.sleep(1)


def away():
    shell("input keyevent KEYCODE_HOME"); time.sleep(2)


def shortcuts():
    """What Android has of this app's shortcuts: only its own part of the list, up to the next app's. A shortcut's own text has
    brackets inside brackets, so it isn't cut up any further."""
    out = shell("dumpsys shortcut") or ""
    parts = re.split(r"^\s*Package: ", out, flags=re.M)[1:]
    return "\n".join(p for p in parts if re.match(re.escape(PKG) + r"(?![\w.])", p))


def shortcut_labels():
    return re.findall(r"\blongLabel=([^,\n]*)", shortcuts())


def agent_id():
    m = re.search(r"\bid=agent-([^,\s]+)", shortcuts())
    return m.group(1) if m else None


def shortcut(agent):
    shell(f"am start -n {PKG}/app.talaria.MainActivity -a app.talaria.action.NEW_CHAT" + (f" --es app.talaria.extra.NEW_CHAT_WITH {agent}" if agent else ""))


def locked():
    return any("showing=true" in l.replace(" ", "").lower() for l in shell("dumpsys window | grep -iE 'isKeyguardShowing|mKeyguardShowing'").splitlines())


def unlock():
    """The phone's own PIN. Plain keys: its dots never show the digits, so type_text would wait until the screen goes dark."""
    for _ in range(3):
        shell("input keyevent KEYCODE_WAKEUP"); shell("wm dismiss-keyguard"); time.sleep(2)
        shell(f"input text {PIN}"); shell("input keyevent KEYCODE_ENTER"); time.sleep(3)
        if not locked(): return


def main():
    global FIFO, LOG
    FIFO, LOG, OLD, NEW = sys.argv[1:5]
    adb("uninstall", PKG, check=False)
    adb("install", "-r", OLD)
    shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
    launch(); add_first_agent()
    print(adb("install", "-r", NEW).strip().splitlines()[-1])
    v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
    check("updated", os.environ["WANT"] in v, v)
    launch(); wait(rid="newChat", timeout=30); time.sleep(2)

    # 1. The held icon: the agent's new chat; a removed agent's says so and opens nothing else. Nothing is sent.
    aid = agent_id()
    check("shortcut_offered", "New chat with Local" in shortcut_labels() and aid is not None, shortcut_labels())
    shell("input keyevent KEYCODE_HOME"); time.sleep(1); shortcut(aid)
    wait(rid="composer", timeout=20); screenshot(f"{OUT}/q1120-new-chat.png")
    check("shortcut_opens_new_chat", has(contains="Local") and runs() == 0)
    hide_keyboard(); to_list(); shortcut("gone")
    try: wait(contains="isn't on this phone any more", timeout=8); told = True
    except TimeoutError: told = False
    check("removed_agent_said", told); check("nothing_else_opened", has(rid="newChat") and not has(rid="composer"))

    # 2. A question away from the app: its choices and Reply; Yes goes once, as offered.
    tap(rid="newChat"); wait(rid="composer", timeout=20)
    tap(rid="composer"); type_text("restart the web server"); tap(rid="send"); time.sleep(3); hide_keyboard()
    away(); asks(); n = said("Has a question")
    check("question_buttons", n is not None and n[2] == ["Yes", "No", "Reply"], n or notices())
    before = reqs("/clarify"); ok = shade("Yes"); screenshot(f"{OUT}/q1120-question.png")
    check("buttons_in_the_shade", ok)
    if ok: tap(text="Yes")
    n = said("Your answer was sent."); closed_shade()
    check("answered", n is not None and reqs("/clarify") == before + 1 and "Yes" in answer(), (n, reqs("/clarify") - before, answer()))

    # 3. Typed in Android's own Reply box. The next question takes the last answer's place, so what is read is this one's.
    away(); asks(); check("second_question_said", said("Has a question") is not None and gone("Your answer was sent."), notices())
    before = reqs("/clarify"); ok = reply("Use the spare one", f"{OUT}/q1120-reply.png")
    n = said("Your answer was sent."); closed_shade()
    check("typed_reply", ok and n is not None and reqs("/clarify") == before + 1 and "Use the spare one" in answer(), (n or notices(), answer()))

    # 4. Answered elsewhere: the notice goes, nothing is sent.
    away(); asks(); check("third_question_said", said("Has a question") is not None, notices())
    before = reqs("/clarify"); cmd("settle")
    check("settled_taken_back", gone("Has a question") and reqs("/clarify") == before, notices())

    # 5. An agent out of reach: never called sent, and the words are in the message box, which is the question's answer.
    away(); asks(); up = said("Has a question"); check("fourth_question_said", up is not None and gone("Your words"), notices())
    cmd("offline"); ok = reply("Not on a Friday")
    n = said("Your words are", timeout=25); closed_shade()
    check("unsure_or_unreachable_said", ok and n is not None and "Your answer was sent" not in n[1]
          and ("It isn't known" in n[1] or "Nothing was sent." in n[1]), n or notices())
    cmd("online"); launch(); wait(rid="questionCard", timeout=40); wait(contains="Not on a Friday", timeout=15); hide_keyboard()
    screenshot(f"{OUT}/q1120-kept.png")
    box = find(rid="composer")
    check("words_kept", box is not None and "Not on a Friday" in (box.get("text") or ""), box.get("text") if box is not None else None)
    cmd("settle"); time.sleep(2)

    # 6. Another prompt joins a question that waits: its buttons go, and only the chat opens.
    away(); asks(); n = said("Has a question"); check("alone_has_buttons", n is not None and n[2] == ["Yes", "No", "Reply"], n or notices())
    asks(); time.sleep(3); n = said("Has a question")
    check("with_another_no_buttons", n is not None and n[2] == [], n or notices())
    cmd("settle"); check("both_taken_back", gone("Has a question"), notices())

    # 7. A question too long for the notice has no buttons. One just short enough is shown whole beside them: look at the picture.
    away(); asks("question Shall I move the photos to the new disk, check each of them against the old disk, tell you which ones differ, empty the old disk, take it out of the pool, and then delete every one of the old backups on the other disks as well?")
    n = said("Has a question"); check("long_question_no_buttons", n is not None and n[2] == [], n or notices())
    cmd("settle"); check("long_one_taken_back", gone("Has a question"), notices())
    asks("question Shall I move the photos to the new disk, check each of them against the old disk, tell you which ones differ, and then empty the old disk and delete the old backups?")
    n = said("Has a question"); check("nearly_long_has_buttons", n is not None and n[2] == ["Yes", "No", "Reply"], n or notices())
    check("nearly_long_says_it_goes_on", n is not None and n[1].startswith("Pull down to read it all"), n or notices())
    ok = shade("Yes")
    if has(contains="Expand"): tap(contains="Expand"); time.sleep(1)  # Android 14 shows the buttons on the closed notice too: opened out, for the picture
    screenshot(f"{OUT}/q1120-longest.png")
    check("read_whole", ok and has(contains="and delete the old backups?"), "and by eye: q1120-longest.png shows its last words")
    closed_shade(); cmd("settle"); check("nearly_long_taken_back", gone("Has a question"), notices())

    # 8. An approval's notice: Deny and Review, nothing to type in, no Allow.
    away(); asks("approval"); n = said("Needs your approval")
    check("approval_only_deny_and_review", n is not None and n[2] == ["Deny", "Review"], n or notices())
    cmd("settle"); check("approval_taken_back", gone("Needs your approval"), notices())

    # 9. A locked phone: the question's notice has no buttons.
    shell(f"locksettings set-pin {PIN}"); shell("input keyevent KEYCODE_SLEEP"); time.sleep(3)
    asks(); n = said("Has a question")
    check("locked_no_buttons", n is not None and n[2] == [], n or notices())
    unlock(); check("unlocked", not locked())
    cmd("settle"); check("locked_one_taken_back", gone("Has a question"), notices())

    # 10. App lock on: one plain "New chat", no agent named, and nothing on a question's notice.
    launch(); to_list(); open_app_settings(); tap(rid="appLockSwitch"); time.sleep(3)
    labels = shortcut_labels()
    check("lock_names_no_agent", "New chat" in labels and "New chat with Local" not in labels, labels)
    away(); check("nothing_asked_yet", not any(x[0] == "A task needs you" for x in notices()), notices())
    asks(); n = said("A task needs you")
    check("lock_question_has_nothing", n is not None and n[0] == "A task needs you" and n[1] == "" and n[2] == [] and not any("bastion" in x[0] + x[1] for x in notices()), n or notices())
    shell(f"am force-stop {PKG}"); time.sleep(1); shortcut(None)
    is_locked = lambda: has(rid="unlock") or has(contains="Unlock Talaria") or has(contains="Talaria is locked")
    end = time.time() + 40
    while not is_locked() and time.time() < end: time.sleep(1)
    check("lock_comes_first", is_locked() and not has(rid="composer")); screenshot(f"{OUT}/q1120-locked.png")
    shell(f"locksettings clear --old {PIN}")

    check("no_crash", app_crashes() == 0)
    print(f"{sum(res)}/{len(res)} passed")


if __name__ == "__main__":
    try: main()
    finally: adb("shell", f"locksettings clear --old {PIN}", check=False)  # a script that stops half-way leaves no PIN for the next
