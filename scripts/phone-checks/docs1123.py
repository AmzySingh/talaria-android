#!/usr/bin/env python3
"""Documents and PDFs, from Share and from the phone's own file picker. A first install. A PDF with words goes as words where the
phone can read them (Android 15 on, or Android 12 to 14 whose PDF part is new enough: said at the start) and as pictures where it can't; a scan as
pictures, and so does a form that is filled in; Word and Excel as words. What was sent is read back from the fake agent. The samples are the unit tests' own (app/src/test/resources/docs).

Usage: docs1123.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
"""
import os
import re
import sys
import time

from drive import adb, add_first_agent, app_crashes, center, clear_field, dump, find, has, nodes, screen_text, screenshot, shell, tap, type_text, wait

FIFO, LOG, OLD, NEW = sys.argv[1:5]
PKG = "app.talaria.staging"
OUT = os.environ.get("OUT", ".")
DOCS = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../../app/src/test/resources/docs")
OFFICE = "application/vnd.openxmlformats-officedocument."
TYPES = {"pdf": "application/pdf", "docx": OFFICE + "wordprocessingml.document", "xlsx": OFFICE + "spreadsheetml.sheet"}
res = []
ids = {}


def check(name, ok, d=""):
    res.append(bool(ok))
    print(("PASS " if ok else "FAIL ") + name + (" - " + str(d)[:300] if d and not ok else ""), flush=True)
    if not ok: screenshot(f"{OUT}/docs1123-{len(res)}.png")


def until(ok, within=60):
    end = time.time() + within
    while time.time() < end:
        if ok(): return True
        time.sleep(1)
    return bool(ok())


def fake(s):
    with open(FIFO, "w") as f:
        f.write(s + "\n")
    time.sleep(0.8)


def launch():
    for _ in range(12):
        shell(f"am start -n {PKG}/app.talaria.MainActivity")
        time.sleep(5)
        if has(text="Wait"): tap(text="Wait"); time.sleep(3)
        if has(rid="firstRunStart") or has(rid="newChat") or has(rid="composer"): return


def runs():
    return [l for l in open(LOG).read().splitlines() if l.startswith("RUN ")]


def hide_keyboard():
    end = time.time() + 5
    while time.time() < end:
        if "mInputShown=true" in shell("dumpsys input_method"):
            shell("input keyevent KEYCODE_BACK"); time.sleep(1.5); return
        time.sleep(0.5)


def to_list():
    for _ in range(6):
        if has(rid="newChat"): return
        shell("input keyevent KEYCODE_BACK"); time.sleep(2)
    launch()


def put(name, called=None):
    called = called or name
    adb("push", f"{DOCS}/{name}", f"/sdcard/Download/{called}")
    shell(f"touch /sdcard/Download/{called}")  # the picker's "Recent" goes by its date, and a push keeps the old one
    shell(f"content call --uri content://media --method scan_file --arg /sdcard/Download/{called}"); time.sleep(1.5)
    ids[called] = re.findall(rf"_id=(\d+), _display_name={re.escape(called)}", shell("content query --uri content://media/external/file --projection _id:_display_name"))[-1]


def note():
    """The note about memory, once after an install, may lie over the page."""
    if has(contains="may remember what you attach"): tap(text="OK"); time.sleep(1)


def share(name):
    to_list(); u = f"content://media/external/file/{ids[name]}"
    shell(f"am start -a android.intent.action.SEND -d {u} -t {TYPES[name.split('.')[-1]]} --eu android.intent.extra.STREAM {u} --grant-read-uri-permission -n {PKG}/app.talaria.MainActivity")
    wait(text=name, timeout=30); tap(text="Local"); time.sleep(1)
    if has(text="Add it"): tap(text="Add it")


def pick(name):
    """Through the phone's own picker, whatever it shows first. It can't be read while its bar runs, its list of recent files may lack the
    newest ones, or show them and fill itself again: so look, do one thing, look again."""
    to_list(); tap(rid="newChat"); wait(rid="composer", timeout=20); hide_keyboard(); tap(contains="Attach"); tap(contains="File (PDF, document or text)"); time.sleep(3)
    start = time.time(); last = None; tapped = False
    def touch(n): x, y = center(n); shell(f"input tap {x} {y}"); time.sleep(3)
    while time.time() - start < 420:
        try: root = dump()
        except RuntimeError: print(f"    picker, {time.time() - start:.0f} s: can't be read yet", flush=True); continue
        if tapped and find(rid="composer", root=root) is not None: return
        mine, downloads, drawer = find(text=name, root=root), [n for n in nodes(root) if n.get("text") == "Downloads" and n.get("resource-id") == "android:id/title"], find(contains="Show roots", root=root)
        state = " | ".join(n.get("text") for n in nodes(root) if n.get("text"))[:200]
        if state != last: print(f"    picker, {time.time() - start:.0f} s: {state}", flush=True); last = state
        if mine is not None: tapped = True; touch(mine)
        elif downloads: touch(downloads[0])
        elif time.time() - start < 20: time.sleep(2)
        elif " Downloads" in state or state.startswith("Downloads"): shell("input swipe 500 1500 500 700 400"); time.sleep(1.5)  # in the folder, further down
        elif drawer is not None: touch(drawer)
        else: time.sleep(2)
    raise TimeoutError(f"the picker never gave {name}")


def arrived(words):
    def ok(): note(); return has(contains=words)
    return until(ok, 90)


def send(words):
    """Sends what is in the box; what the agent got: (all its text, how many pictures)."""
    n = len(runs()); hide_keyboard(); tap(rid="composer"); clear_field(); type_text(words); hide_keyboard(); tap(rid="send")
    if not until(lambda: len(runs()) > n, 40): return "", -1
    time.sleep(1); got = open(LOG + ".input").read(), int(re.search(r"PICTURES (\d+) LIST true", runs()[-1]).group(1))
    fake("finish Read."); time.sleep(4); return got


def clear():
    for _ in range(12):
        if not has(contains="Remove "): return
        tap(contains="Remove "); time.sleep(0.5)


def nothing_readable(words):
    """No file of the app has these words in it. That it can look at all shows in how many files there are and how much it reads in them."""
    d = f"/data/data/{PKG}"; got = shell(f"su 0 sh -c 'find {d} -type f | wc -l; find {d} -type f -exec cat {{}} + | wc -c; grep -rl \"{words}\" {d}; true'").split("\n")
    check("nothing_readable_on_disk", len(got) >= 2 and int(got[0] or 0) > 5 and int(got[1] or 0) > 1000 and not "".join(got[2:]).strip(), got)


def words_chip(name):
    return any((n.get("text") or "").startswith("Words only") for n in nodes()) and has(contains=name)


adb("uninstall", PKG, check=False)
print(adb("install", "-r", NEW).strip().splitlines()[-1])
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
v = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip(); check("version", os.environ["WANT"] in v, v)
sdk = int(shell("getprop ro.build.version.sdk")); ext = int(shell("getprop build.version.extensions.s").strip() or 0); READS = sdk >= 35 or ext >= 13
print(f"Android {sdk}, its updates at {ext}: a PDF's words " + ("can be read here" if READS else "can't be read here, so it goes as pictures"), flush=True)
launch(); add_first_agent()
for n in ("guide.pdf", "scan.pdf", "long.pdf", "form.pdf", "signed.pdf", "report.docx", "budget.xlsx", "locked.docx"): put(n)
half = os.path.join(OUT, "half.docx"); open(half, "wb").write(open(f"{DOCS}/report.docx", "rb").read()[:9000]); adb("push", half, "/sdcard/Download/half.docx")
shell("content call --uri content://media --method scan_file --arg /sdcard/Download/half.docx"); time.sleep(1.5)
ids["half.docx"] = re.findall(r"_id=(\d+), _display_name=half\.docx", shell("content query --uri content://media/external/file --projection _id:_display_name"))[-1]

offered = lambda t: PKG in shell(f"cmd package query-activities --brief -a android.intent.action.SEND -t {t}")
check("offered_for_documents_only", offered(TYPES["docx"]) and offered(TYPES["xlsx"]) and not offered("application/octet-stream") and not offered("application/zip"))

def the_four(how, get):
    """A PDF with words, a scan, Word and Excel, each brought in by [get] and sent."""
    # ---- a PDF with words, one page of it a picture ----
    get("guide.pdf")
    if READS:
        check(f"{how}_pdf_as_words", arrived("Words only") and words_chip("guide.pdf"), screen_text()[-14:])
        check(f"{how}_pdf_says_what_stays", has(contains="not its pictures and charts") and has(contains="guide.pdf: Page 3 has few or no words."), screen_text()[-14:]); screenshot(f"{OUT}/docs1123-{how}-pdf.png")
        if how == "share": nothing_readable("Keep the flow")
        t, p = send("sum up"); print("    " + t.replace("\n", "\n    "), flush=True)
        check(f"{how}_pdf_sent", p == 0 and all(x in t for x in ("--- Page 1 ---", "Keep the flow at 35 degrees", "£12.50 and lasts a year — no longer", "Café, naïve and coöperate", "--- Page 3 ---\n(no words on this page)", "The last page has words again")), (p, t[:200]))
        check(f"{how}_columns_one_after_the_other", 0 < t.find("Left column, line 12") < t.find("Right column, line 1 ") , t[t.find("Page 2"):][:200])
    else:
        check(f"{how}_pdf_as_pictures", arrived("4 pages") and has(contains="guide.pdf") and not has(contains="Words only"), screen_text()[-14:])
        t, p = send("sum up"); check(f"{how}_pdf_sent", p == 4, p)
    # ---- a scan ----
    get("scan.pdf"); check(f"{how}_scan_as_pictures", arrived("3 pages") and has(contains="scan.pdf") and not has(contains="Words only"), screen_text()[-14:]); t, p = send("read it"); check(f"{how}_scan_sent", p == 3, p)
    # ---- Word and Excel ----
    get("report.docx"); check(f"{how}_word", arrived("Words only") and has(contains="report.docx: Text deleted with"), screen_text()[-14:]); screenshot(f"{OUT}/docs1123-{how}-word.png")
    t, p = send("sum up"); check(f"{how}_word_sent", p == 0 and "  4.1 Within 30 days" in t and "Pump | £120.00 | two years / guarantee" in t and "SECRET" not in t, (p, t[:200])); check(f"{how}_word_not_in_the_bubble", has(contains="[report.docx]") and not has(contains="Within 30 days"))
    get("budget.xlsx"); check(f"{how}_excel", arrived("Words only") and has(contains="The hidden sheet “Costs” is left out."), screen_text()[-14:])
    t, p = send("sum up"); check(f"{how}_excel_sent", p == 0 and "Rent, March\t2026-03-01\t£1,234.50\t12.5%" in t and "SECRET" not in t, (p, t[:200]))


the_four("share", share)
if READS:
    # ---- its pages as pictures after all ----
    share("guide.pdf"); arrived("Words only"); hide_keyboard(); tap(contains="Send guide.pdf as pictures"); check("as_pictures_instead", until(lambda: has(contains="4 pages") and not has(contains="Words only"), 90), screen_text()[-14:]); t, p = send("look"); check("as_pictures_sent", p == 4 and "Keep the flow" not in t, p)
    # ---- too much for one message ----
    share("long.pdf"); check("long_asks", until(lambda: has(contains="long.pdf” has 120 pages, more text than fits in one message."), 90), screen_text()[-14:]); m = re.search(r"Pages 1 to (\d+) fit", " ".join(x for x in screen_text() if x)); screenshot(f"{OUT}/docs1123-long.png")
    check("says_what_fits", m, screen_text()); tap(text="Attach"); check("those_pages", arrived(f"long.pdf, pages 1 to {m.group(1) if m else '?'}"), screen_text()[-14:]); t, p = send("sum up")
    check("long_sent", p == 0 and f"This is page number {m.group(1) if m else '?'} of" in t and "This is page number 1 of" in t and 100_000 < len(t.encode()) < 201_000, len(t.encode()))
else:
    share("long.pdf"); check("long_asks", until(lambda: has(contains="long.pdf” has 120 pages. Each goes as a picture, 5 at most."), 90), screen_text()[-14:]); tap(text="Cancel"); time.sleep(2)

# ---- a form that is filled in: never as an empty one. The picture the agent got shows what is in it, or the box said that it doesn't ----
def drawn(name, box):
    """Is anything written in this part of the picture? (left, top, right, bottom of the page of 400 by 200)"""
    from PIL import Image
    i = Image.open(LOG + ".jpg").convert("L"); k = i.width / 400; i.save(f"{OUT}/docs1123-{name}-{sdk}.jpg")
    return sum(v < 110 for v in i.crop([round(v * k) for v in box]).getdata()) > 100


PICTURES = sdk >= 35 or not READS  # Android 12 to 14 that can read the words: they draw nothing of it, so the words go, and the box says what stays behind
ON_TOP = "Anything filled in, typed or drawn on top of its pages is left out."


def as_words(name, words):
    share(name); check(name[:-4] + "_as_words", arrived("Words only") and words_chip(name), screen_text()[-14:]); hide_keyboard()
    check(name[:-4] + "_says_what_stays", has(contains=f"{name}: {ON_TOP}"), screen_text()[-14:]); t, p = send("read it"); check(name[:-4] + "_sent", p == 0 and words in t, (p, t[:200]))


if PICTURES:
    share("form.pdf"); check("form_as_a_picture", arrived("1 page") and has(contains="form.pdf") and not has(contains="Words only"), screen_text()[-14:]); hide_keyboard(); screenshot(f"{OUT}/docs1123-form.png")
    check("form_says_what_stays", has(contains="form.pdf: " + ON_TOP) == (sdk < 35), screen_text()[-14:]); t, p = send("read it"); check("form_sent", p == 1 and "Name and yearly" not in t, (p, t[:200]))
    seen = [drawn("form", b) for b in ((20, 82, 148, 98), (152, 82, 348, 98), (20, 142, 198, 158))]; print(f"    in the picture: the question {seen[0]}, what is filled in {seen[1]}, the note typed on it {seen[2]}", flush=True)
    check("form_picture_as_it_was_said", seen == [True, sdk >= 35, sdk >= 35], seen)
    # ---- a letter with a note typed on it, a stamp and a signature drawn by hand. Android draws no signature: the picture says so ----
    stamps = sdk >= 35 and ext >= 18
    share("signed.pdf"); check("signed_as_a_picture", arrived("1 page") and has(contains="signed.pdf") and not has(contains="Words only"), screen_text()[-14:]); hide_keyboard()
    check("signed_says_what_is_missing", has(contains="signed.pdf: " + (ON_TOP if sdk < 35 else "Some of what was drawn or stamped on its pages is left out.")), screen_text()[-14:]); t, p = send("read it")
    seen = [drawn("signed", b) for b in ((20, 18, 300, 34), (20, 62, 218, 78), (20, 102, 218, 118), (20, 142, 218, 158))]; print(f"    in the picture: the letter {seen[0]}, the note typed on it {seen[1]}, the stamp {seen[2]}, the signature {seen[3]}", flush=True)
    check("signed_picture_as_it_was_said", p == 1 and seen == [True, sdk >= 35, stamps, False], (p, seen))
else:
    as_words("form.pdf", "Name and yearly income:"); as_words("signed.pdf", "Please sign this letter")

# ---- kept while the app is away ----
share("report.docx"); arrived("Words only"); hide_keyboard(); shell("input keyevent KEYCODE_HOME"); time.sleep(3); shell(f"am kill {PKG}"); time.sleep(2); check("closed", not shell(f"pidof {PKG} || true").strip()); launch(); to_list(); tap(rid="newChat"); wait(rid="composer", timeout=20)
check("kept_after_the_app_was_closed", until(lambda: words_chip("report.docx") and has(contains="report.docx: Text deleted with"), 20), screen_text()[-14:]); t, p = send("now"); check("then_sent", "4.1 Within 30 days" in t)
# ---- refused, in plain words ----
for name, words in (("locked.docx", "is protected with a password. Save a copy without one"), ("half.docx", "is damaged, or only a part of it is there")):
    share(name); check("refused_" + name, until(lambda: has(contains=words), 40), screen_text()[-6:]); tap(text="OK"); time.sleep(1)
clear(); to_list()
the_four("picker", pick)  # last: it isn't ours, and stopping here leaves the rest told
check("no_crash", app_crashes() == 0)
print(f"{sum(res)}/{len(res)} passed")
