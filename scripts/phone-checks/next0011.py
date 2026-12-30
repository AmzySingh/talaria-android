#!/usr/bin/env python3
"""0.0.11 on the emulator: a notice for each approval, Undo that is offered again, and a job's result one tap from its job.

Only what a phone shows and a unit test can't: Android's own shade, an app that Android closed, an update with a notice up, a finger that
pulls the message box down and straight up, the clipboard, a tablet's width, and a reply that is written while words of it are chosen.
What the agent still waits for is asked of the fake agent itself: that is how a Deny is known to have answered its own approval.

Usage: next0011.py <fifo> <fake.log> <old.apk> <new.apk>   (FakeHermesMain on 8642, its second agent on 8643; WANT = the new version's name)
"""
import json
import os
import re
import sys
import time
import urllib.request
import zipfile

import quick1120 as q
from drive import (FAKE_PORT, SECOND_FAKE_URL, adb, add_first_agent, app_crashes, bounds, center, clear_field, dump, fill_agent, find, has,
                   nodes, open_agents, open_projects, screen_text, screenshot, shell, tap, type_text, wait)
from quick1120 import OUT, PKG, away, check, closed_shade, hide_keyboard, launch, notices, said, to_list

q.FIFO, q.LOG, OLD, NEW = sys.argv[1:5]
BUILD, LOGS, CACHE, PHOTOS = "rm -rf build", "rm -rf logs", "rm -rf cache", "rm -rf photos"
JOB = "aaaaaaaaaaa1"
GONE, IN_CHAT = "That request is gone. Nothing was denied.", "Open the chat to answer."


def until(ok, within=30):
    end = time.time() + within
    while time.time() < end:
        if ok(): return True
        time.sleep(0.5)
    return bool(ok())


def lines(start, part=""):
    return [l for l in open(q.LOG).read().splitlines() if l.startswith(start) and part in l]


def cmd(s, wait_for_it=True):
    n = len(lines("CMD "))
    with open(q.FIFO, "w") as f: f.write(s + "\n")
    if wait_for_it and not until(lambda: len(lines("CMD ")) > n): raise TimeoutError(f"the fake agent didn't take: {s}")


def seen(timeout=20, **what):
    try: wait(timeout=timeout, **what); return True
    except TimeoutError: return False


def send(words=None):
    """Whether the task started."""
    n = q.runs()
    if words: tap(rid="composer"); type_text(words)
    hide_keyboard(); tap(rid="send"); return until(lambda: q.runs() > n)


def ask_and_leave(words):
    to_list(); tap(rid="newChat"); wait(rid="composer", timeout=20)
    if not send(words): raise TimeoutError("the task never started")
    hide_keyboard(); away()


def asks(command):
    """The agent asks: each time under a number of its own."""
    cmd("step uptime"); cmd("stepok"); cmd(command)


# ---- notices ----

def waits():
    """What the newest task waits for, by the agent's own word."""
    run = lines("RUN ")[-1].split()[1]
    r = urllib.request.Request(f"http://127.0.0.1:{FAKE_PORT}/v1/runs/{run}",
                               headers={"Authorization": "Bearer emulator-test-key-0123456789"})
    with urllib.request.urlopen(r, timeout=10) as a: return [p.get("command") or p["kind"] for p in json.load(a)["pending_controls"]]


def answers():
    return [l.rsplit(" ", 1)[-1] for l in lines("REQ ", "/approval ")]


def up(words):
    return any(words in n[1] for n in notices())


def tap_deny(words):
    """Deny in the shade, on the notice that shows [words]: opened out if it isn't, also out of a group of them."""
    q.stop_the_clock(); shell("cmd statusbar expand-notifications"); time.sleep(2)
    for _ in range(10):
        rows = [r for r in nodes(dump()) if (r.get("resource-id") or "").endswith("/expandableNotificationRow")]
        mine = [r for r in rows if any(words in (n.get("text") or "") for n in r.iter("node"))]
        inside = list(mine[-1].iter("node")) if mine else []  # the last one: a group's row comes before those in it
        folded = lambda row: [n for n in row.iter("node") if (n.get("content-desc") or "").startswith("Expand")]
        deny = next((n for n in inside if n.get("text") == "Deny"), None)
        # A group that is open has everyone's Deny in it: only a row with one is the notice itself.
        if deny is not None and sum(n.get("text") == "Deny" for n in inside) == 1:
            x, y = center(deny)
            screenshot(f"{OUT}/n0011-shade-{words.split()[-1]}.png")
            shell(f"input tap {x} {y}")
            return True
        more = next((folded(r) for r in reversed(mine or rows) if folded(r)), [])  # itself, else the closed group it is in
        if more: x, y = center(more[0]); shell(f"input tap {x} {y}")
        else: shell("input swipe 540 1500 540 1000 400")
        time.sleep(1.5)
    print("no Deny for", words, "in the shade:", screen_text(), flush=True); return False


def closed_by_android():
    """The app's process ends, as when Android needs its memory: its notices stay."""
    pid = shell(f"pidof {PKG} || true").strip()
    if pid: shell(f"su 0 kill -9 {pid}")
    return until(lambda: not shell(f"pidof {PKG} || true").strip(), 10)


def left_by_the_old_version():
    """An approval's notice from before the update. Which command it shows isn't told to the new version: nothing is denied from it."""
    ask_and_leave("tidy up the build server")
    asks(f"approvalfor 0 {BUILD}")  # 0: no limit, so no clock in the notice, and the shade can be read
    check("old_version_says_it", until(lambda: up(BUILD), 20), notices())
    print(adb("install", "-r", NEW).strip().splitlines()[-1])
    v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
    check("updated", os.environ["WANT"] in v, v)
    if not up(BUILD):
        print("NOTE: Android took the old notice away with the update; its Deny is only in the unit tests", flush=True)
        return
    n = len(answers())
    check("old_notice_has_a_deny", tap_deny(BUILD))
    ok = said(IN_CHAT)
    closed_shade()
    check("old_deny_opens_the_chat_instead", ok is not None, notices()); time.sleep(4)
    check("old_deny_sends_nothing", len(answers()) == n and waits() == [BUILD], (answers(), waits()))


def three_at_once():
    ask_and_leave("clean the old server")
    asks("question Which disk first?")
    asks(f"approvalfor 0 {BUILD}")
    asks(f"approvalfor 0 {LOGS}")
    all_up = until(lambda: up("Which disk first?") and up(BUILD) and up(LOGS))
    now = [n for n in notices() if n[0]]  # one without words is Android's own, for the group it makes of them
    check("a_notice_each", all_up and len(now) == 3, now)
    check("titles_say_which", sorted(n[0].split(" · ")[0] for n in now) ==
          ["Has a question", "Needs your approval", "Needs your approval"], now)
    check("approvals_have_deny_and_review", [n[2] for n in now if n[0].startswith("Needs")] == [["Deny", "Review"]] * 2, now)
    check("never_an_allow", not any("allow" in b.lower() for n in now for b in n[2]), now)
    n = len(answers())
    check("deny_of_the_second", tap_deny(LOGS))
    ok = said("Denied.")
    closed_shade()
    check("denied_said", ok is not None, notices())
    check("only_its_own_was_denied", answers()[n:] == ["deny"] and waits() == ["clarify", BUILD], (answers()[n:], waits()))
    check("denied_goes_by_itself", until(lambda: not up("Denied."), 40))
    check("the_others_stay", up(BUILD) and up("Which disk first?") and not up(LOGS), notices())

    # Closed by Android with three up.
    asks(f"approvalfor 0 {CACHE}")
    check("another_one", until(lambda: up(CACHE)), notices())
    check("closed", closed_by_android())
    time.sleep(3)
    check("they_stay_without_the_app", up(BUILD) and up(CACHE) and up("Which disk first?"), notices())
    n = len(answers())
    check("deny_without_the_app", tap_deny(BUILD))
    ok = said("Denied.")
    closed_shade()
    check("denied_all_the_same", ok is not None and answers()[n:] == ["deny"] and waits() == ["clarify", CACHE],
          (notices(), answers()[n:], waits()))
    check("closed_again", closed_by_android())
    cmd(f"swap {PHOTOS}")  # the same number asks for something else now
    n = len(answers())
    check("deny_of_what_was_asked_before", tap_deny(CACHE))
    ok = said(GONE)
    closed_shade()
    check("gone_said", ok is not None, notices()); time.sleep(4)
    check("the_new_command_isnt_denied", len(answers()) == n and waits() == ["clarify", PHOTOS], (answers()[n:], waits()))
    launch()
    away()
    cmd("settle")
    check("settled_all_go", until(lambda: not any(n[0].startswith(("Has a", "Needs")) for n in notices())), notices())
    cmd("finish All tidy."); launch(); to_list()


# ---- in the app ----

def undo_offline():
    chat = "Tailscale ACL tidy-up"; patches = lambda: len(lines("REQ ", " PATCH "))
    count = lambda: sum(n.get("text") == chat for n in nodes())
    to_list()
    tap(text=chat)
    wait(rid="composer", timeout=20)
    tap(contains="Chat options")
    tap(text="Archive")
    x, y = center(wait(rid="toastButton", timeout=8))
    cmd("offline", False)
    time.sleep(0.6)
    shell(f"input tap {x} {y}")
    check("undo_failed_says_why", seen(contains="Still archived. Can't reach Local."), screen_text()[-6:])
    screenshot(f"{OUT}/n0011-undo.png")
    n = patches()
    time.sleep(12)
    check("undo_still_offered", has(rid="toastButton") and count() == 0)  # an ordinary Undo is gone after 8 s
    cmd("online")
    tap(rid="toastButton")
    check("undo_brings_it_back", seen(text=chat, timeout=30), screen_text())
    time.sleep(3); shell("input swipe 540 700 540 1500 300"); time.sleep(5)
    check("back_once", count() == 1 and patches() == n + 1, (count(), patches() - n))


def box_down_and_up():
    """Down and up in one go. Send rests for 0.8 s after the box gets smaller: the way up has to come within that, or it shows nothing."""
    to_list()
    tap(text="Disk space on ci-1")
    wait(rid="composer", timeout=20)
    tap(rid="composer")
    type_text("clear the caches")
    hide_keyboard()
    step = int(shell("wm size").strip().split("x")[-1]) * 12 // 100
    x, low = center(wait(rid="deskGrip"))

    def pull(x, y, dy, rest):
        moves = "".join(f"input motionevent MOVE {x} {y + dy * i // 4}; {rest}" for i in range(1, 5))
        return f"input motionevent DOWN {x} {y}; {moves}input motionevent UP {x} {y + dy}; "
    shell(pull(x, low, -step, "sleep 0.1; ")); wait(rid="writingDesk"); time.sleep(1); quick = False
    for _ in range(5):
        x2, high = center(find(rid="deskGrip"))
        both = pull(x2, high, step, "sleep 0.1; ") + "a=$(date +%s%3N); " + pull(x, low, -step, "") + "echo $(($(date +%s%3N) - a))"
        ms = int(shell(both).strip().splitlines()[-1])
        print(f"up again {ms} ms after it was let go", flush=True); time.sleep(1)
        if not has(rid="writingDesk"): shell(pull(x, low, -step, "sleep 0.1; ")); time.sleep(1); continue
        if ms < 750: quick = True; break
    if not quick: print("NOTE: this phone was too slow for the pause; the unit test has it", flush=True)
    check("box_is_large_again", has(rid="writingDesk")); n = q.runs(); tap(rid="send")
    check("sent_on_the_first_tap", until(lambda: q.runs() > n))
    time.sleep(5)
    check("and_once", q.runs() == n + 1, q.runs() - n)
    cmd("finish Cleared."); time.sleep(2); hide_keyboard(); to_list()


def sheet(path):
    """One row: a word, a sum, and a text whose look (;;;) shows nothing."""
    site = "http://schemas.openxmlformats.org"
    x = f'xmlns="{site}/spreadsheetml/2006/main" xmlns:r="{site}/officeDocument/2006/relationships"'
    rels = '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">%s</Relationships>'
    kind = f"{site}/officeDocument/2006/relationships/"
    link = lambda name, to: f'<Relationship Id="{name}" Type="{kind}{name}" Target="{to}"/>'
    text = lambda s, look: f'<c s="{look}" t="inlineStr"><is><t>{s}</t></is></c>'
    row = f'{text("March", 0)}<c s="0"><v>1250</v></c>{text("SECRET margin", 1)}'
    with zipfile.ZipFile(path, "w") as z:
        z.writestr("_rels/.rels", rels % link("officeDocument", "xl/workbook.xml"))
        z.writestr("xl/_rels/workbook.xml.rels", rels % (link("worksheet", "sheet.xml") + link("styles", "styles.xml")))
        z.writestr("xl/workbook.xml", f'<workbook {x}><sheets><sheet name="Rent" sheetId="1" r:id="worksheet"/></sheets></workbook>')
        z.writestr("xl/styles.xml", f'<styleSheet {x}><numFmts><numFmt numFmtId="200" formatCode=";;;"/></numFmts>'
                   '<cellXfs><xf numFmtId="0"/><xf numFmtId="200"/></cellXfs></styleSheet>')
        z.writestr("xl/sheet.xml", f'<worksheet {x}><sheetData><row r="1">{row}</row></sheetData></worksheet>')


def hidden_text():
    path = os.path.join(OUT, "rent.xlsx"); sheet(path); there = "/sdcard/Download/rent.xlsx"
    adb("push", path, there)
    shell(f"content call --uri content://media --method scan_file --arg {there}")
    time.sleep(2)
    files = shell("content query --uri content://media/external/file --projection _id:_display_name")
    n = re.findall(r"_id=(\d+), _display_name=rent\.xlsx", files)[-1]
    to_list(); u = f"content://media/external/file/{n}"
    shell(f"am start -a android.intent.action.SEND -d {u} -t application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
          f" --eu android.intent.extra.STREAM {u} --grant-read-uri-permission -n {PKG}/app.talaria.MainActivity")
    wait(text="rent.xlsx", timeout=30); tap(text="Local"); time.sleep(1)
    if has(text="Add it"): tap(text="Add it")

    def read():
        if has(contains="may remember what you attach"): tap(text="OK"); time.sleep(1)  # said once after an install
        return has(contains="Words only")
    check("sheet_read", until(read, 60), screen_text()[-12:])
    check("says_what_is_left_out", has(contains="rent.xlsx: Hidden rows, columns or cells are left out."), screen_text()[-12:])
    screenshot(f"{OUT}/n0011-sheet.png")
    check("sheet_goes", send("sum it up")); time.sleep(1); got = open(q.LOG + ".input").read()
    check("hidden_text_stays_behind", "March\t1250" in got and "SECRET" not in got, got)
    cmd("finish Read.")
    time.sleep(2)
    to_list()


def pasted():
    """What is on the clipboard, by putting it into the message box."""
    # Android shows what was copied for a while, at the bottom left, over the box: a tap there would go to that.
    until(lambda: "ClipboardOverlay" not in shell("dumpsys window windows"), 30)
    tap(rid="composer"); time.sleep(1.5); shell("input keyevent KEYCODE_PASTE"); time.sleep(1.5)
    n = find(rid="composer")
    got = (n.get("text") or "") if n is not None else ""
    clear_field()
    hide_keyboard()
    return got


def job_results():
    cmd("receipt delivered"); cmd("jobchat Night backup | [SILENT]\\n**All backups** are there.")
    long = "Every disk was looked at, and what it holds was counted. " * 6
    cmd("jobchat Long report | " + "\\n\\n".join(f"Paragraph {i}. {long}" for i in range(1, 13)))
    to_list()
    tap(rid="openScheduled")
    wait(rid="jobList", timeout=20)
    tap(rid=f"open-{JOB}")
    wait(rid=f"details-{JOB}")
    tap(rid=f"results-{JOB}")
    listed = seen(rid="otherList") and seen(text="Night backup") and has(text="Job results")
    check("one_tap_to_the_results", listed, screen_text())
    screenshot(f"{OUT}/n0011-results.png"); shell("input keyevent KEYCODE_BACK")
    check("back_to_the_open_job", seen(rid=f"details-{JOB}"), screen_text())
    check("asks_the_job_nothing", not lines("REQ ", " POST /api/jobs"))
    tap(rid=f"edit-{JOB}"); wait(rid="jobName", timeout=20); hide_keyboard()
    for _ in range(14):
        if has(rid="jobResult"): break
        shell("input swipe 540 1600 540 900 400"); time.sleep(0.8)
    n = find(rid="jobResult"); says = n.get("text") if n is not None else None
    check("form_says_where_to_read", says == "You can read it in Job results, in the menu of the chat list. It isn't sent to you.", says)
    to_list()
    tap(rid="listMenu")
    tap(text="Job results")
    tap(text="Night backup")
    wait(rid="copyAnswer", timeout=20)
    screenshot(f"{OUT}/n0011-result.png")
    tap(rid="copyAnswer")
    time.sleep(1)
    to_list()
    tap(rid="newChat")
    wait(rid="composer", timeout=20)
    got = pasted()
    check("copied_without_the_mark", got == "**All backups** are there.", repr(got))
    to_list()


# ---- a reply that is written while it is read ----
FIRST = "Everything on the old server was looked at before anything was moved."
REPLY = "\n\n".join((FIRST, "The **second** part follows, with `df -h` in it.", "## What to run",
    "Copy the folder first, then look at the *sizes* once more.",
    "```sh\nrsync -a /srv/old/ /srv/new/\ndu -sh /srv/new\nsystemctl restart smbd\necho finished\n```", "## What it holds",
    "| Folder | Size | Files |\n|---|--:|--:|\n| photos | 812 GB | 48,210 |\n| music | 96 GB | 9,317 |\n"
    "| papers | 4 GB | 2,655 |\n| films | 1,204 GB | 731 |",
    *(f"Note number {i}: this folder was counted twice, and both counts were the same in the end." for i in range(1, 9)),
    "- keep the old disks\n- until Friday",
    "That is all of it."))
SHOWN = [FIRST, "What to run", "rsync -a /srv/old/ /srv/new/", "echo finished", "48,210", "1,204 GB",
          "Note number 8", "until Friday", "That is all of it."]


def written(words, at_once=3):
    """The agent writes [words], a few at a time. The fake puts the space back that each piece was cut at."""
    w = words.split(" ")
    for i in range(0, len(w), at_once): cmd("delta " + " ".join(w[i:i + at_once]).replace("\n", "\\n"), False); time.sleep(0.25)


def all_of_it():
    """Every text of the reply, read from its start to its end."""
    plain = lambda s: re.sub(r"[^\w]", "", s); whole = plain(REPLY); found = set(); before = None
    for _ in range(9): shell("input swipe 540 800 540 1700 200"); time.sleep(0.3)
    time.sleep(1)
    for _ in range(25):
        talk = find(rid="conversation")
        now = [n.get("text") for n in talk.iter("node") if n.get("text")]
        found |= {t for t in now if plain(t) and plain(t) in whole}
        if now == before: break
        before = now; shell("input swipe 540 1400 540 1000 500"); time.sleep(0.8)
    return found


def streamed():
    tap(rid="newChat")
    wait(rid="composer", timeout=20)
    check("asked", send("move the files"))
    cmd("step ls /srv/old"); cmd("stepok")
    hide_keyboard()
    head, rest = REPLY.split("## What to run", 1)
    written(head)
    wait(contains="part follows", timeout=20)
    time.sleep(1)
    x1, y1, _, _ = bounds(find(contains=FIRST))
    shell(f"input swipe {x1 + 70} {y1 + 28} {x1 + 70} {y1 + 28} 900")
    time.sleep(1)
    screenshot(f"{OUT}/n0011-chosen.png")
    middle, rest = ("## What to run" + rest).split("## What it holds", 1)
    written(middle)
    time.sleep(1)
    screenshot(f"{OUT}/n0011-still-chosen.png")
    shell("input keycombination KEYCODE_CTRL_LEFT KEYCODE_C")
    time.sleep(1)
    got = pasted(); check("what_was_chosen_stays", got == "Everything", repr(got))
    written("## What it holds" + rest)
    cmd("finish " + REPLY.replace("\n", "\\n"))
    wait(contains="Worked for", timeout=30)
    time.sleep(2)
    end = all_of_it()
    screenshot(f"{OUT}/n0011-end.png")
    check("all_of_it_is_there", all(any(s in t for t in end) for s in SHOWN), end)
    shell(f"am force-stop {PKG}")
    launch()
    to_list()
    tap(text="move the files")
    wait(rid="composer", timeout=20)
    hide_keyboard()
    time.sleep(2)
    again = all_of_it(); screenshot(f"{OUT}/n0011-again.png")
    check("opened_again_it_reads_the_same", end == again, ("only at the end:", end - again, "only opened again:", again - end))
    to_list()


# ---- 1280 dp ----

def across(name, rid, left, right):
    """[rid] stands from [left] to [right], in dp of a screen with 1.5 pixels to one."""
    n = find(rid=rid); b = bounds(n) if n is not None else None
    check(name, b is not None and abs(b[0] / 1.5 - left) <= 3 and abs(b[2] / 1.5 - right) <= 3, b)


def tablet():
    open_agents()
    tap(rid="addAgent")
    fill_agent("Cloud", SECOND_FAKE_URL)
    tap(rid="saveAgent")
    time.sleep(3)
    to_list()
    open_projects()
    tap(text="New project")
    tap(rid="projectName")
    type_text("Replace the NAS")
    hide_keyboard()
    tap(text="Local · Fleet security review")
    tap(text="Cloud · Draft reply to supplier")
    tap(text="Create project")
    wait(rid="projectHeader", timeout=30)
    to_list()
    try:
        shell("wm size 1920x1200"); shell("wm density 240"); time.sleep(4); launch(); time.sleep(3)
        tap(rid="listMenu")
        tap(text="Job results")
        tap(text="Long report")
        wait(rid="continueHere", timeout=30)
        time.sleep(2)
        screenshot(f"{OUT}/n0011-wide-result.png")
        text = [bounds(n) for n in nodes() if (n.get("text") or "").startswith("Paragraph ")]
        check("a_result_in_the_middle", text and all(b[0] / 1.5 >= 273 and b[2] / 1.5 <= 1007 for b in text), text)
        across("its_button_too", "continueHere", 276, 1004)
        title = find(rid="otherTitle")
        check("its_title_at_the_left", title is not None and bounds(title)[0] / 1.5 < 80, title is not None and bounds(title))
        to_list()
        open_projects()
        tap(text="Replace the NAS")
        wait(rid="projectHeader", timeout=30)
        wait(rid="conversation", timeout=20)
        hide_keyboard()
        time.sleep(2)
        screenshot(f"{OUT}/n0011-wide-project.png")
        across("a_project_in_the_middle", "conversation", 260, 1020)
        tabs = [find(rid=f"projectTab-{i}") for i in (0, 1)]
        ends = [bounds(t) for t in tabs if t is not None]
        check("its_tabs_keep_the_width", len(ends) == 2 and ends[0][0] / 1.5 < 80 and ends[1][2] / 1.5 > 1200, ends)
    finally:
        shell("wm size reset"); shell("wm density reset"); time.sleep(3)
    check("size_put_back", "Override" not in shell("wm size") + shell("wm density"))
    launch()
    to_list()
    check("the_list_is_back", has(rid="newChat"))


adb("uninstall", PKG, check=False)
adb("install", "-r", OLD)
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
launch(); add_first_agent()
left_by_the_old_version()
launch()
cmd("settle")
cmd("finish Tidy.")
to_list()
check("agent_and_key_kept", not has(contains="rejected"))
three_at_once()
undo_offline()
box_down_and_up()
hidden_text()
job_results()
streamed()
tablet()
check("no_crash", app_crashes() == 0)
print(f"{sum(q.res)}/{len(q.res)} passed")
