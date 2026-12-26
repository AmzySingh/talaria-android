#!/usr/bin/env python3
"""What a locked phone shows of a notice, why a task couldn't finish, and a quiet "Denied.".

Hardest here, as nothing else can show it: a real lock screen with a PIN, on a phone set to hide sensitive notices, read from the
lock screen itself. Everything the script changes on the phone (that setting, the PIN, the app lock, the notice put aside) is put back, also when it
stops half-way.
Not done here: a tap on the running task's own Stop. Its clock ticks every second, and Android can't read such a screen.

Usage: notices1123.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
"""
import os
import re
import sys
import time

import notify132 as switches
import quick1120 as q
from drive import adb, app_crashes, add_first_agent, center, find, has, nodes, open_app_settings, screen_text, screenshot, shell, tap, wait
from quick1120 import PIN, PKG, OUT, away, check, closed_shade, cmd, launch, locked, notices, said, shade, stop_the_clock, to_list, unlock

HIDE = "lock_screen_allow_private_notifications"
SHOW = "lock_screen_show_notifications"
LINE = "Commands and chat names can show on your lock screen. Turn on Lock the app to hide them."
CHAT = "zebra backups"  # words no lock screen has by itself
SECRETS = ("zebra", "Local", "nginx", "limit is reached", "approval", "Couldn't finish ·", "Deny")


def until(cond, timeout=20):
    end = time.time() + timeout
    while time.time() < end:
        if cond():
            return True
        time.sleep(0.7)
    return bool(cond())


def lock():
    """The phone asleep and locked, then its screen on again. Android locks a few seconds after the screen goes dark."""
    shell("input keyevent KEYCODE_SLEEP")
    if not until(locked, 40):
        raise RuntimeError("the phone never locked: nothing can be said about its lock screen")
    shell("input keyevent KEYCODE_WAKEUP"); time.sleep(2)


def lock_screen(words, timeout=30):
    """All that can be read on the lock screen once [words] stand there, or what there is after [timeout]. Newer Androids keep
    notices folded away under the clock: pulled down, still locked, they are the same ones. Android 16 makes a notice that was
    already seen (it came while the phone was in use) an icon there: a tap on it, still locked, opens it out. All read on the way counts."""
    end = time.time() + timeout
    seen = []; before = []
    while time.time() < end:
        seen = [t for t in screen_text() if t]
        if any(words in t for t in seen):
            break
        icon = next((n for n in nodes() if (n.get("content-desc") or "").startswith("Talaria notification")), None)
        if icon is not None and timeout > 10 and time.time() > end - timeout * 0.7:
            print("only its icon on the lock screen; tapped", flush=True); before += seen
            x, y = center(icon); shell(f"input tap {x} {y}"); time.sleep(3); continue
        shell("input keyevent KEYCODE_WAKEUP"); shell("cmd statusbar expand-notifications"); time.sleep(1.5)
    if not locked():
        raise RuntimeError("the phone isn't locked: this isn't its lock screen")
    return seen + [t for t in before if t not in seen]


def others_aside():
    """Another app's notice (Android's own "Security & privacy") put aside: on Android 16's lock screen only the newest is read,
    the rest are folded into icons."""
    for block in shell("dumpsys notification --noredact").split("NotificationRecord(")[1:]:
        package = re.search(r"\bpkg=(\S+)", block.split("\n", 1)[0]); key = re.search(r"\bkey=([^\s:]+)", block)
        if package and package.group(1) != PKG and key and key.group(1) not in q.ASIDE:
            q.ASIDE.append(key.group(1)); shell(f"cmd notification snooze --for 1200000 '{key.group(1)}' 2>&1")


def says_only(name, words, comes=None):
    """The lock screen says [words] and nothing of the chat, the agent, the command or the reason. [comes]: what makes the notice come,
    once the phone is locked; then the words must stand there by themselves, no icon tapped."""
    stop_the_clock(); others_aside(); lock()
    if comes: comes(); time.sleep(4)
    seen = lock_screen(words, 9 if comes else 30); screenshot(f"{OUT}/n1123-{name}.png")
    told = [t for t in seen for s in SECRETS if s.lower() in t.lower()]
    check(f"{name}_says_it", any(words in t for t in seen), seen)
    check(f"{name}_says_no_more", not told, told or seen)
    closed_shade(); unlock(); check(f"{name}_unlocked", not locked())


def ask(words=CHAT):
    launch(); switches.new_chat_send(words); away()


def end_with(command, title):
    cmd(command); n = said(title); check("came: " + title, n is not None, n or notices()); return n


def counts_down():
    """Whether a notice of the app, other than the running task's, has a running clock."""
    for block in shell("dumpsys notification --noredact").split("NotificationRecord(")[1:]:
        if f"pkg={PKG} " in block.split("\n", 1)[0] + " " and not q.ongoing(block) and "android.showChronometer=Boolean (true)" in block:
            return True
    return False


app_lock_touched = False


def app_lock(on):
    """Turns the app lock on or off in the app's settings. Off asks for the phone's PIN, as opening the locked app does. Whether it is so."""
    shell(f"am start -n {PKG}/app.talaria.MainActivity"); time.sleep(4)
    for _ in range(4):
        if has(rid="newChat") or has(rid="composer"): break
        if has(contains="Unlock Talaria") or has(contains="PIN"):
            shell(f"input text {PIN}"); shell("input keyevent KEYCODE_ENTER")
        elif has(rid="unlock"): tap(rid="unlock")
        time.sleep(3)
    def is_so():
        n = find(rid="appLockSwitch")
        return n is not None and n.get("checked") == ("true" if on else "false")
    to_list(); open_app_settings(); wait(rid="appLockSwitch", timeout=30)
    if not is_so():
        tap(rid="appLockSwitch"); time.sleep(2)
        if not on and (has(text="Confirm it's you") or has(contains="PIN")):
            shell(f"input text {PIN}"); shell("input keyevent KEYCODE_ENTER")
    return until(is_so)


def main():
    global app_lock_touched
    q.FIFO, q.LOG, old, new = sys.argv[1:5]
    switches.FIFO, switches.LOG = q.FIFO, q.LOG
    adb("uninstall", PKG, check=False)
    adb("install", "-r", old)
    shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
    launch(); add_first_agent()
    print(adb("install", "-r", new).strip().splitlines()[-1])
    v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
    check("updated", os.environ["WANT"] in v, v)
    launch(); wait(rid="newChat", timeout=30)

    # 1. Settings says what the lock screen can show, while the app lock is off.
    to_list(); open_app_settings(); switches.reach(rid="notify-lockscreen")
    check("settings_line", has(text=LINE)); screenshot(f"{OUT}/n1123-settings.png")

    # 2. A phone that hides sensitive notices while locked: read from its lock screen. The approval's own notice counts down, and
    # Android can't read a screen that never stands still; what a locked phone shows of it has no clock.
    shell(f"locksettings set-pin {PIN}"); shell(f"settings put secure {SHOW} 1"); shell(f"settings put secure {HIDE} 0")
    check("phone_hides", shell(f"settings get secure {HIDE}").strip() == "0")
    to_list(); ask(); cmd("approval"); n = said("Needs your approval · ")
    check("approval_deny_and_review", n is not None and n[2] == ["Deny", "Review"], n or notices())
    says_only("hidden_approval", "A task needs you")
    cmd("settle"); cmd("finish Fine."); said("Done · "); to_list(); ask(); time.sleep(2)
    says_only("comes_while_locked", "A task needs you", lambda: cmd("approval"))
    cmd("settle"); end_with("finish All backups are fine.", "Done · "); says_only("hidden_done", "A task finished")
    ask(); n = end_with("fail HTTP 429: The usage limit has been reached", "Couldn't finish · ")
    check("failure_says_why", n is not None and n[1] == "Local: The model's limit is reached", n)
    says_only("hidden_failed", "A task couldn't finish")

    # 3. The app lock on: the notice itself says no more, whatever the phone shows.
    shell(f"settings put secure {HIDE} 1")
    app_lock_touched = True; check("app_lock_on", app_lock(True))
    to_list(); switches.new_chat_send(CHAT); away(); cmd("approval"); n = said("A task needs you")
    check("lock_on_approval", n is not None and n[0] == "A task needs you" and n[1] == "" and n[2] in ([], ["Review"]), n or notices())
    says_only("applock_approval", "A task needs you")
    cmd("settle"); cmd("finish All backups are fine."); n = said("A task finished")
    check("lock_on_done", n is not None and n[1] == "" and n[2] == [], n or notices())
    check("lock_on_no_names", not any("zebra" in x[0] + x[1] for x in notices()), notices())
    off = app_lock(False); check("app_lock_off_again", off); app_lock_touched = not off

    # 4. "Denied." is quiet and goes by itself. This approval says "0 seconds" as its limit, which the app counts as none: its notice
    # has no clock, so the shade can be read and Deny tapped there.
    to_list(); ask(); cmd("approvalfor 0 sudo systemctl restart nginx"); n = said("Needs your approval · ")
    check("no_clock_on_it", n is not None and not counts_down(), n or notices())
    ok = shade("Deny"); check("deny_in_the_shade", ok)
    if ok: tap(text="Deny")
    check("denied_said", said("Denied.") is not None, notices()); closed_shade()
    check("denied_goes_by_itself", until(lambda: not any("Denied." in x[1] for x in notices()), 40), notices())
    cmd("finish Left it alone.")

    check("no_crash", app_crashes() == 0)
    print(f"{sum(q.res)}/{len(q.res)} passed")
    return 0 if all(q.res) else 1


def put_back(before):
    """Each step by itself: one that fails is said, and the rest is still done."""
    if app_lock_touched:
        try:
            if locked(): unlock()
            if not app_lock(False): print("CLEANUP ERROR: the app lock is still on", flush=True)
        except Exception as e: print(f"CLEANUP ERROR (app lock): {e}", flush=True)
    for key in dict.fromkeys(q.ASIDE):  # else the next task's notice would stay away for 20 minutes
        adb("shell", f"cmd notification unsnooze '{key}'", check=False)
    for name, value in before.items():
        adb("shell", f"settings delete secure {name}" if value in ("", "null") else f"settings put secure {name} {value}", check=False)
    adb("shell", f"locksettings clear --old {PIN}", check=False)  # no PIN is left for the next script


if __name__ == "__main__":
    before = {name: (shell(f"settings get secure {name}") or "").strip() for name in (HIDE, SHOW)}
    try: code = main()
    finally: put_back(before)
    sys.exit(code)
