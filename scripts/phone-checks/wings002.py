#!/usr/bin/env python3
"""The one wing, and a card that comes gently.

The wing: beside "Chats" and on the home screen it is folded with nothing new and open while an agent works or something waits;
a working row has one, with what is being done; the lock screen has it folded and it is gone once unlocked. The card: a finger
on Deny while the approval still comes does nothing, not even Deny; once it stands there Deny works at once.

The card takes 220 ms, less than any script can aim in. So Android is told to run its animations 60 times slower for that part:
taps on the place of Deny (known from the same question before) while the card is nearly there, and a picture taken in between
that shows it was only partly there; another one that it can still be seen while it goes.

Usage: wings002.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
"""
import os
import re
import struct
import subprocess
import sys
import time

from drive import (ADB, app_crashes, adb, add_first_agent, bounds, center, find, has, nodes, open_app_settings, screenshot,
                   shell, tap, type_text, wait)

FIFO, LOG, OLD, NEW = sys.argv[1:5]
PKG = "app.talaria.staging"
WIDGET = f"{PKG}:id/widgetRoot"
OUT = os.environ.get("OUT", ".")
PIN = "1111"
SLOWER, TAKES, LEAVES = 60, 0.22 * 60, 0.15 * 60  # so a card takes 13 s to come and 9 s to go
res = []


def check(name, ok, d=""):
    res.append(bool(ok))
    print(("PASS " if ok else "FAIL ") + name + (" - " + str(d)[:200] if d else ""), flush=True)


def until(what, timeout=20):
    """What [what] gives, once it gives something: never a fixed time (a slow phone)."""
    end = time.monotonic() + timeout
    while True:
        r = what()
        if r or time.monotonic() > end: return r
        time.sleep(0.5)


def look():
    return [(n.get("resource-id"), n.get("text"), n.get("bounds")) for n in nodes()]


def lines(start, part=""):
    return [l for l in open(LOG).read().splitlines() if l.startswith(start) and part in l]


def cmd(s):
    """Told to the fake agent, and done by it: it writes that down."""
    n = len(lines("CMD "))
    with open(FIFO, "w") as f:
        f.write(s + "\n")
    until(lambda: len(lines("CMD ")) > n)


def answers():
    """What the agent was sent for its approvals, in order."""
    return [l.rsplit(" CHOICE ", 1)[1].strip() for l in lines("REQ ", " CHOICE ")]


def locked():
    return has(rid="unlock") or has(contains="Unlock Talaria") or has(contains="Talaria is locked")


def launch():
    def up():
        if has(text="Wait"): tap(text="Wait")  # Android's "isn't responding", on a slow phone
        return has(rid="firstRunStart") or has(rid="newChat") or has(rid="composer") or locked()
    for _ in range(6):
        shell(f"am start -n {PKG}/app.talaria.MainActivity")
        if until(up, 12): return


def on_top():
    return PKG in shell("dumpsys activity activities | grep -m1 topResumedActivity || true")


def back():
    was = look(); shell("input keyevent KEYCODE_BACK"); until(lambda: look() != was, 5)


def home():
    shell("input keyevent KEYCODE_HOME"); until(lambda: not on_top() and nodes()[0].get("package") != PKG, 10)


def to_list():
    if not on_top(): launch()
    for _ in range(8):
        if has(rid="newChat"): return
        back()
    launch(); wait(rid="newChat")


def hide_keyboard():
    if until(lambda: "mInputShown=true" in shell("dumpsys input_method"), 2): back()


def ask(text):
    """A new chat with a task that works; the chat stays open."""
    to_list(); tap(rid="newChat"); wait(rid="composer", timeout=20)
    n = len(lines("RUN ")); tap(rid="composer"); type_text(text); tap(rid="send")
    until(lambda: len(lines("RUN ")) > n); hide_keyboard()


def named(tag, all_):
    return [n for n in all_ if (n.get("resource-id") or "").split("/")[-1] == tag]


def mark():
    """The wing beside "Chats": "open", "folded" or None. One reading of the screen."""
    all_ = nodes(); title = min((n for n in all_ if n.get("text") == "Chats"), key=lambda n: bounds(n)[1], default=None)
    if title is None: return None
    l, t, _, b = bounds(title)
    for tag, says in (("wings", "open"), ("wingsFolded", "folded")):
        if any(t <= center(n)[1] <= b and bounds(n)[2] <= l for n in named(tag, all_)): return says
    return None


def working_row():
    """The words of the row whose agent works, if a wing stands beside them."""
    all_ = nodes()
    for n in all_:
        if (n.get("text") or "").startswith("Working · "):
            _, t, _, b = bounds(n)
            if any(t <= center(w)[1] <= b for w in named("wings", all_)): return n.get("text")
    return None


def picture():
    """The screen's own pixels: (width, height, bytes, four to a pixel)."""
    raw = subprocess.run([ADB, "exec-out", "screencap"], capture_output=True).stdout
    w, h = struct.unpack("<II", raw[:8]); return w, h, raw[len(raw) - w * h * 4:]


def gold(pic, box):
    """How many pixels in [box] are the wing's gold."""
    w, _, px = pic; l, t, r, b = box
    return sum(px[(y * w + x) * 4:(y * w + x) * 4 + 3] == b"\xff\xd7\x00" for y in range(t, b) for x in range(l, r))


def differs(a, b, box):
    """Which part of [box] isn't the same in both pictures, 0 to 1 (every fourth pixel each way)."""
    w = a[0]; l, t, r, d = box; at = [(y * w + x) * 4 for y in range(t, d, 4) for x in range(l, r, 4)]
    return sum(a[2][i:i + 3] != b[2][i:i + 3] for i in at) / max(1, len(at))


def lowest(card):
    """The lowest quarter of the card, where some of it is seen while it goes until most of its time is over."""
    l, t, r, b = card; return l + (r - l) // 10, b - (b - t) // 4, r - (r - l) // 10, b - 4


def drawn(pic, box):
    """Which part of [box] isn't the bare ground (the colour at the screen's left edge there), 0 to 1."""
    w, _, px = pic; l, t, r, b = box; g = (t * w + 2) * 4; at = [(y * w + x) * 4 for y in range(t, b, 4) for x in range(l, r, 4)]
    return sum(px[i:i + 3] != px[g:g + 3] for i in at) / max(1, len(at))


def widget_says():
    n = find(rid=WIDGET)
    return (n.get("content-desc") or "") if n is not None else ""


def widget_shows(words):
    """The home screen's page with the widget, once it says [words]: what it says, which wing it shows, and the picture with the wing's place (None: no wing)."""
    home()
    if not until(lambda: has(rid=WIDGET), 5):  # Android may have put it on the second page
        w, h = map(int, shell("wm size").strip().split()[-1].split("x"))
        shell(f"input swipe {int(w * 0.85)} {h // 2} {int(w * 0.15)} {h // 2} 300"); wait(rid=WIDGET)
    until(lambda: words in widget_says(), 15)
    wing = next((n for n in nodes() if re.search("widgetWings(Open|Folded)$", n.get("resource-id") or "")), None); pic = picture()
    return widget_says(), wing.get("resource-id").split("/")[-1] if wing is not None else None, (pic, bounds(wing)) if wing is not None else None


def answer(*labels):
    """Android's own question, by any of its words; then until it has gone."""
    def asked():
        all_ = nodes()
        return next((n for t in labels for n in all_ if (n.get("text") or "").strip().lower() == t.lower()), None)
    q = until(asked, 30)
    if q is None: return False
    x, y = center(q); shell(f"input tap {x} {y}"); until(lambda: asked() is None, 10); return True


def down_to(rid):
    w, h = map(int, shell("wm size").strip().split()[-1].split("x"))
    for _ in range(12):
        if has(rid=rid): return
        shell(f"input swipe {w // 2} {int(h * 0.70)} {w // 2} {int(h * 0.45)} 500")


adb("uninstall", PKG, check=False)
adb("install", "-r", OLD)
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
launch()
add_first_agent()
print(adb("install", "-r", NEW).strip().splitlines()[-1])
v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
check("updated", os.environ["WANT"] in v, v)
launch(); wait(rid="newChat", timeout=30)
motion = shell("settings get global animator_duration_scale").strip()
pin_set = False


def animations(scale):
    """[scale] times as long; None: as the phone had it."""
    if scale is not None: shell(f"settings put global animator_duration_scale {scale}")
    elif motion in ("", "null"): shell("settings delete global animator_duration_scale")
    else: shell(f"settings put global animator_duration_scale {motion}")


try:
    # ---- 1. the list and the home screen: folded with nothing new, open while an agent works ----
    check("folded_with_nothing_new", until(lambda: mark() == "folded"), mark()); screenshot(f"{OUT}/w002-folded.png")
    open_app_settings(); down_to("getMore"); tap(rid="getMore"); wait(rid="getMorePage"); down_to("addWidget"); tap(rid="addWidget")
    check("widget_placed", answer("Add to home screen", "Add automatically", "Add"))
    says, wing, folded = widget_shows("Nothing new"); check("widget_nothing_new", says == "Talaria. Nothing new" and wing == "widgetWingsFolded", (says, wing)); screenshot(f"{OUT}/w002-widget-folded.png")

    launch(); ask("check the network please"); cmd("tool tailscale status")
    check("chat_line_has_a_wing", until(lambda: has(contains="Working · 1 step") and has(rid="wings"))); screenshot(f"{OUT}/w002-chat.png")
    to_list(); check("row_says_what_it_does", until(lambda: (working_row() or "") == "Working · Running tailscale status"), working_row())
    check("open_while_it_works", mark() == "open", mark()); screenshot(f"{OUT}/w002-open.png")
    says, wing, opened = widget_shows("1 working"); check("widget_working", says == "Talaria. 1 working" and wing == "widgetWingsOpen", (says, wing)); screenshot(f"{OUT}/w002-widget-open.png")
    # Both are drawn in gold, and they aren't the same shape.
    check("widget_wing_opens", folded and opened and min(gold(*folded), gold(*opened)) > 500 and differs(folded[0], opened[0], opened[1]) > 0.1,
          folded and opened and (gold(*folded), gold(*opened), round(differs(folded[0], opened[0], opened[1]), 2)))

    # ---- 2. a card that comes: a finger on it counts only once it stands there ----
    launch(); to_list(); tap(contains="Working · "); wait(rid="composer", timeout=20)
    cmd("approval rm -rf build/old"); wait(rid="approvalCard", timeout=30)
    card, deny = bounds(find(rid="approvalCard")), center(wait(rid="choice-deny")); full = picture(); screenshot(f"{OUT}/w002-card.png")
    animations(SLOWER); start = time.monotonic(); cmd("settle"); time.sleep(LEAVES * 0.25); going = picture()
    wait(rid="approvalCard", gone=True, timeout=20); check("nothing_answered_yet", answers() == [], answers())
    check("it_can_be_seen_going", drawn(going, lowest(card)) > 0.5, round(drawn(going, lowest(card)), 2))  # its picture: the card itself is no longer there
    time.sleep(max(0, LEAVES * 1.3 - (time.monotonic() - start))); without = picture()
    def still():  # the row "Add now" comes back in the card's place, as slowly; until nothing there moves any more
        global without
        was = without; time.sleep(3); without = picture(); return differs(was, without, card) < 0.002
    until(still, 40); screenshot(f"{OUT}/w002-gone.png")
    check("then_it_has_gone", differs(full, without, card) > 0.5, round(differs(full, without, card), 2))
    cmd("approval rm -rf build/old"); start = time.monotonic()
    time.sleep(TAKES * 0.4); half = picture()  # before that a tap would fall on the chat behind it
    taps = 0
    while time.monotonic() - start < TAKES * 0.7:  # nearly in its place, and seconds before it stands there
        shell(f"input tap {deny[0]} {deny[1]}"); taps += 1
    came, missing = differs(without, half, card), differs(full, half, card)
    check("it_was_only_partly_there", came > 0.02 and missing > 0.02, (round(came, 3), round(missing, 3)))
    wait(rid="choice-deny", timeout=40)
    check("a_finger_on_it_did_nothing", taps and answers() == [] and has(rid="approvalCard"), (taps, answers()))
    until(lambda: bounds(find(rid="approvalCard")) == card, 20); animations(None)
    check("it_stands_where_it_should", bounds(find(rid="approvalCard")) == card, (bounds(find(rid="approvalCard")), card))
    tap(rid="choice-deny"); check("then_deny_works_at_once", until(lambda: answers() == ["deny"]), answers())
    wait(rid="approvalCard", gone=True, timeout=20); check("and_it_goes", True)

    # ---- 3. something to read opens it too; read, it folds ----
    to_list(); cmd("finish All is well."); check("open_with_something_to_read", until(lambda: has(contains="Finished") or not working_row()) and mark() == "open", mark())
    tap(contains="check the network"); until(lambda: has(contains="All is well.")); to_list(); check("read_it_folds", until(lambda: mark() == "folded"), mark())

    # ---- 4. the lock screen ----
    shell(f"locksettings set-pin {PIN}"); pin_set = True
    open_app_settings(); down_to("appLockSwitch"); tap(rid="appLockSwitch"); wait(rid="lockAfter-0"); tap(rid="lockAfter-0"); wait(contains="At once also asks")
    home(); shell(f"am start -n {PKG}/app.talaria.MainActivity"); until(locked)
    for _ in range(3):  # Android's own question lies over it; on 14 the first Back only closes its keyboard
        if until(lambda: has(contains="Unlock Talaria") or has(contains="PIN"), 8): back()
        if until(lambda: has(rid="unlock"), 3): break
    check("lock_screen_has_it_folded", until(lambda: has(rid="unlock") and has(rid="wingsFolded")) and not has(rid="wings")); screenshot(f"{OUT}/w002-lock.png")
    tap(rid="unlock"); until(lambda: has(contains="Unlock Talaria") or has(contains="PIN")); type_text(PIN); shell("input keyevent KEYCODE_ENTER")
    check("unlocked_it_is_gone", until(lambda: not locked() and (has(rid="newChat") or has(rid="appLockSwitch"))) and not has(rid="unlock"))
finally:
    animations(None)
    try:
        if pin_set:
            launch()
            if locked():
                if has(rid="unlock"): tap(rid="unlock")
                until(lambda: has(contains="Unlock Talaria") or has(contains="PIN")); type_text(PIN); shell("input keyevent KEYCODE_ENTER"); until(lambda: not locked())
            to_list(); open_app_settings(); down_to("appLockSwitch")
            if find(rid="appLockSwitch").get("checked") == "true":
                asks = lambda: has(contains="Confirm it's you") or has(contains="PIN")
                off = lambda: has(rid="appLockSwitch") and find(rid="appLockSwitch").get("checked") == "false"
                tap(rid="appLockSwitch"); until(lambda: asks() or off())
                if asks(): type_text(PIN); shell("input keyevent KEYCODE_ENTER")
                check("lock_off_again", until(off))
    except Exception as e:  # what went wrong first is said below; the phone is put back all the same
        check("lock_off_again", False, e)
    finally:
        if pin_set: adb("shell", f"locksettings clear --old {PIN}", check=False)  # the next script mustn't meet a locked phone

check("no_crash", app_crashes() == 0)
print(f"{sum(res)}/{len(res)} passed")
