#!/usr/bin/env python3
"""Projects: two agents' chats linked on the phone, a swipe between them, decisions kept with them, words sent across only after a look at
them ("Send to AtomGPU…"), and the "Ask AtomGPU" sheet that goes to the project's other chat. Nothing of it posts to an agent, but for a model picked.
Tags inside bottom sheets can't be seen by uiautomator: they are read by their words.
Usage: project1111.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642 and 8643; WANT = the new version's name)
"""
import os
import re
import sys
import time
from drive import (adb, app_crashes, clear_field, dump, find, has, nodes, screenshot, SECOND_FAKE_URL,
                   shell, tap, type_text, wait, add_first_agent, fill_agent, open_agents, open_projects)

FIFO, LOG, OLD, NEW = sys.argv[1:5]
PKG = "app.talaria.staging"
OUT = os.environ.get("OUT", ".")
results = []


def check(name, ok, detail=""):
    results.append(bool(ok))
    print(("PASS " if ok else "FAIL ") + name + (" - " + str(detail)[:200] if detail else ""), flush=True)


def launch():
    for _ in range(12):
        shell(f"am start -n {PKG}/app.talaria.MainActivity")
        time.sleep(5)
        if has(text="Wait"):
            tap(text="Wait")
            time.sleep(3)
        if has(rid="firstRunStart") or has(rid="newChat") or has(rid="composer"):
            return


def hide_keyboard():
    time.sleep(0.5)
    if "mInputShown=true" in shell("dumpsys input_method"):
        shell("input keyevent KEYCODE_BACK")
        time.sleep(1)


def to_list():
    for _ in range(8):
        if has(rid="newChat"):
            return
        shell("input keyevent KEYCODE_BACK")
        time.sleep(1)
    raise TimeoutError("back to chat list")


def posts():
    # Read-only lists/history are fine; project work must cause no writes to either fake.
    return sum(" POST " in line for line in open(LOG).read().splitlines())


def bounds(n):
    b = re.findall(r"\d+", n.get("bounds") or "")
    return tuple(map(int, b)) if len(b) == 4 else (0, 0, 0, 0)


def selected(rid, root=None):
    n = find(rid=rid, root=root)
    return n is not None and (n.get("selected") == "true" or n.get("checked") == "true")


def wait_tab(index, title, timeout=15):
    """Wait until tab `index` is exclusively selected and `title` is visible, checked on one UI dump."""
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        root = dump()
        if (selected(f"projectTab-{index}", root=root)
                and not selected(f"projectTab-{1 - index}", root=root)
                and find(text=title, root=root) is not None):
            return root
        time.sleep(0.3)
    raise TimeoutError(f"tab {index} / {title} did not become current")


def display_size(root=None):
    out = shell("dumpsys window displays") or ""
    m = re.search(r"cur=(\d+)x(\d+)", out)
    if m:
        return int(m.group(1)), int(m.group(2))
    max_x, max_y = 0, 0
    for n in nodes(root):
        _, _, x2, y2 = bounds(n)
        max_x, max_y = max(max_x, x2), max(max_y, y2)
    return max_x, max_y


def ime_top(screen_h):
    """Return (top_y, diag) for the visible soft keyboard window, or (None, diag) if not established."""
    out = shell("dumpsys window windows") or ""
    matched_blocks = []
    for block in out.split("Window #")[1:]:
        head = block.split("\n")[0]
        if "InputMethod" not in head:
            continue
        matched_blocks.append(head.strip())
        if "mHasSurface=false" in block or "isVisible=false" in block:
            continue
        m_frame = (
            re.search(r"mShownFrame=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", block)
            or re.search(r"mFrame=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", block)
            or re.search(r"frame=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", block)
        )
        if m_frame:
            fy1, fy2 = int(m_frame.group(2)), int(m_frame.group(4))
            # On Android 14+, InputMethod's mFrame spans [0, statusBarH][w, screenH] and reports the real keyboard
            # top via mGivenContentInsets / mGivenVisibleInsets; inspect insets FIRST so statusBarH isn't mistaken for IME top.
            m_insets = (
                re.search(r"mGivenContentInsets=\[\d+,(\d+)\]\[\d+,\d+\]", block)
                or re.search(r"mGivenVisibleInsets=\[\d+,(\d+)\]\[\d+,\d+\]", block)
            )
            if m_insets:
                inset_top = int(m_insets.group(1))
                top = fy1 + inset_top
                if inset_top > 0 and 0 < top < fy2 and top < screen_h:
                    return top, f"frame=({fy1},{fy2}) inset_top={top}"
            # Fall back to mFrame's top only when it starts well below the status bar (>25% of screen height).
            if fy1 > screen_h // 4 and fy1 < screen_h and fy2 > fy1:
                return fy1, f"frame=({fy1},{fy2})"
    return None, f"no visible InputMethod boundary (matched={matched_blocks[:3]})"


def visible_composer(root=None):
    """Return the visible composer node inside the active viewport (not an off-screen pager sibling)."""
    root = root if root is not None else dump()
    sw, _ = display_size(root)
    matches = [n for n in nodes(root) if n.get("resource-id") == "composer"]
    for n in matches:
        x1, y1, x2, y2 = bounds(n)
        cx = (x1 + x2) // 2
        if x2 > x1 and (sw == 0 or 0 <= cx <= sw):
            return n
    return matches[0] if matches else None


def composer_text(root=None):
    n = visible_composer(root)
    return (n.get("text") or "") if n is not None else None


def composer_visible_above_keyboard(root):
    comp = visible_composer(root)
    if comp is None:
        return False, "composer not found"
    _, sh = display_size(root)
    kb_top, kb_diag = ime_top(sh)
    x1, y1, x2, y2 = bounds(comp)
    h = y2 - y1
    if kb_top is None or sh <= 0 or kb_top >= sh:
        return False, f"keyboard boundary unknown ({kb_diag}) bounds=({x1},{y1},{x2},{y2}) h={h} screen_h={sh}"
    ok = (x2 > x1) and (h >= 24) and (y1 >= 0) and (y2 <= kb_top + 4) and (y2 <= sh)
    return ok, f"bounds=({x1},{y1},{x2},{y2}) h={h} ime_top={kb_top} screen_h={sh} ({kb_diag})"


adb("uninstall", PKG, check=False)
adb("install", "-r", OLD)
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
launch()
add_first_agent(name="Homelab")
adb("install", "-r", NEW)
launch()
version = shell(f"dumpsys package {PKG} | grep -m1 versionName").strip()
check("updated", os.environ["WANT"] in version, version)
wait(rid="newChat", timeout=30)

# Add second fake agent on 8643.
open_agents()
tap(rid="addAgent")
fill_agent("AtomGPU", SECOND_FAKE_URL)
tap(rid="saveAgent")
time.sleep(3)
to_list()
wait(rid="listMenu", timeout=20)
time.sleep(2)

before = posts()
open_projects()
tap(text="New project")
tap(rid="projectName"); type_text("Replace the NAS"); hide_keyboard()
# Existing conversations supplied by MockupSeed, not new agent calls.
tap(text="Homelab · Fleet security review")
tap(text="AtomGPU · Draft reply to supplier")
tap(text="Create project")
wait(rid="projectHeader", timeout=30)
check("persistent_header", has(text="Replace the NAS"))

tap(text="Owner decisions")
wait(rid="projectDecisionEdit", timeout=15)
tap(rid="projectDecisionEdit"); type_text("Keep the old disks until Friday"); hide_keyboard()
tap(text="Save decisions")
wait(text="Keep the old disks until Friday", timeout=15)

# Swipe within the chat area across >50% of the pager's width (85% -> 15%), away from the header and bottom strip.
n = find(rid="projectPager")
x1, y1, x2, y2 = bounds(n)
y = (y1 + y2) // 2
start_x = x1 + int((x2 - x1) * 0.85)
end_x = x1 + int((x2 - x1) * 0.15)
shell(f"input swipe {start_x} {y} {end_x} {y} 500")
try:
    swiped_root = wait_tab(1, "Draft reply to supplier")
except TimeoutError:
    swiped_root = dump()  # other_agent_selected still reports failure independently
check("swipe_keeps_header_and_decisions",
      find(text="Replace the NAS", root=swiped_root) is not None
      and find(text="Keep the old disks until Friday", root=swiped_root) is not None)
check("other_agent_selected",
      selected("projectTab-1", root=swiped_root) and not selected("projectTab-0", root=swiped_root))

# Explicitly establish destination tab before seeding its draft so a swipe failure cannot cascade.
tap(rid="projectTab-1")
wait_tab(1, "Draft reply to supplier")
tap(rid="composer"); type_text("My existing draft"); hide_keyboard()
check("draft_typed", composer_text() == "My existing draft", repr(composer_text()))

# The strip steps aside while typing; in short landscape header & tabs also step aside
# so the composer stays visible with non-zero bounds above the keyboard.
tap(rid="composer"); time.sleep(1.5)
p_root = dump()
p_ok, p_detail = composer_visible_above_keyboard(p_root)
check("keyboard_hides_strip_portrait",
      find(rid="projectStrip", root=p_root) is None
      and find(rid="projectHeader", root=p_root) is not None
      and find(rid="projectTab-0", root=p_root) is not None
      and p_ok, p_detail)
screenshot(f"{OUT}/project1111-keyboard-portrait.png")
hide_keyboard()
if int(shell("getprop ro.build.version.sdk")) >= 36: print("sideways not looked at: Android 16 can't be turned here (drive.py)")
else:
    auto, rot = shell("settings get system accelerometer_rotation").strip(), shell("settings get system user_rotation").strip()
    try:
        shell("settings put system accelerometer_rotation 0"); shell("settings put system user_rotation 1"); time.sleep(3)
        tap(rid="composer"); time.sleep(1.5)
        l_root = dump()
        l_ok, l_detail = composer_visible_above_keyboard(l_root)
        check("keyboard_hides_strip_landscape",
              find(rid="projectStrip", root=l_root) is None
              and find(rid="projectHeader", root=l_root) is None
              and find(rid="projectTab-0", root=l_root) is None
              and l_ok, l_detail)
        screenshot(f"{OUT}/project1111-keyboard-landscape.png")
        hide_keyboard()
    finally:  # the phone's rotation goes back even if a step fails
        shell(f"settings put system user_rotation {rot if rot.isdigit() else 0}")
        shell(f"settings put system accelerometer_rotation {auto if auto.isdigit() else 1}")
        time.sleep(3)
check("strip_back_after_keyboard", has(rid="projectStrip") and has(rid="projectHeader") and has(rid="projectTab-0"))

# From the left chat, prepare text but cancel: the other chat's draft is exactly as it was.
tap(rid="projectTab-0")
wait_tab(0, "Fleet security review")
tap(text="Send to AtomGPU…")
wait(rid="projectPassEdit", timeout=15)
check("destination_named_before_release", has(contains="To AtomGPU") and has(contains=SECOND_FAKE_URL[-4:]))
tap(rid="projectPassEdit"); type_text("Private details"); hide_keyboard()
tap(text="Cancel"); tap(text="Discard")
tap(rid="projectTab-1")
wait_tab(1, "Draft reply to supplier")
check("cancel_keeps_draft_exact", composer_text() == "My existing draft", repr(composer_text()))

# Add: the destination tab opens with exactly the old draft, a blank line, and the edited excerpt; nothing is sent.
tap(rid="projectTab-0")
wait_tab(0, "Fleet security review")
tap(text="Send to AtomGPU…")
wait(rid="projectPassEdit", timeout=15)
tap(rid="projectPassEdit"); type_text("Private details")
clear_field(); type_text("Approved excerpt only"); hide_keyboard()
tap(text="Add to other chat")
dest_root = wait_tab(1, "Draft reply to supplier")
check("destination_tab_selected", selected("projectTab-1", root=dest_root) and not selected("projectTab-0", root=dest_root))
want = "My existing draft\n\nApproved excerpt only"
check("composer_exactly_draft_plus_excerpt", composer_text(dest_root) == want, repr(composer_text(dest_root)))
time.sleep(1)
check("project_never_posts", posts() == before, f"before={before} after={posts()}")
screenshot(f"{OUT}/project1111-pass.png")

# The one sheet, from the model picker, says that it goes to the project's chat of that agent, and puts the words there below the rest.
tap(rid="projectTab-0")
wait_tab(0, "Fleet security review")
hide_keyboard()
tap(rid="picker"); tap(contains="Ask AtomGPU instead", timeout=20)
wait(text="Put it in the box", timeout=15)
check("goes_to_the_project_chat", has(text="Goes to") and has(contains="Replace the NAS project: “Draft reply to supplier”") and has(text="New chat"))
screenshot(f"{OUT}/project1111-ask.png")
tap(text="Put it in the box")
dest_root = wait_tab(1, "Draft reply to supplier")
end = time.monotonic() + 15
while composer_text() == want and time.monotonic() < end: time.sleep(0.5)
got = composer_text() or ""
check("question_below_the_draft", got.startswith(want + "\n\n") and len(got) > len(want) + 4, repr(got))
check("asking_never_posts", posts() == before, f"before={before} after={posts()}")

# 0.0.7: a model picked in the project's chat is in that chat's row too: opened from the list it has it, also while the agent can't say so.
def in_the_bar(words, timeout=30):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        root = dump(); bar = find(rid="picker", root=root)
        l, t, r, b = bounds(bar) if bar is not None else (0, 0, 0, 0)
        for n in nodes(root):
            x1, y1, x2, y2 = bounds(n)
            if words in (n.get("text") or "") + (n.get("content-desc") or "") and l <= x1 < x2 <= r and t <= y1 < y2 <= b: return True
        time.sleep(0.5)
    return False


tap(rid="projectTab-0")
wait_tab(0, "Fleet security review")
hide_keyboard()
check("the_chats_own_model", in_the_bar("opus-5-5"))
tap(rid="picker"); wait(text="ALL MODELS", timeout=20); time.sleep(1); tap(text="claude-haiku-5-5"); tap(text="Done")
end = time.monotonic() + 30
while not re.search(r" POST /api/sessions/\S+/model ", open(LOG).read()) and time.monotonic() < end: time.sleep(0.5)  # the agent has it
check("picked_in_the_project", in_the_bar("haiku-5-5") and posts() == before + 1, f"before={before} after={posts()}")
with open(FIFO, "w") as f: f.write("offline\n")
to_list()
tap(text="Fleet security review")
wait(rid="composer", timeout=30)
check("opened_from_its_row_it_has_it", in_the_bar("haiku-5-5"))
screenshot(f"{OUT}/project1111-row.png")
with open(FIFO, "w") as f: f.write("online\n")
before += 1  # that pick, and nothing else

# Force-stop and reopen: the local link and decisions survive, with no send.
shell(f"am force-stop {PKG}")
launch()
wait(rid="listMenu", timeout=30)
open_projects()
tap(text="Replace the NAS")
wait(rid="projectHeader", timeout=30)
check("project_survives_restart", has(text="Keep the old disks until Friday"))
check("restart_never_posts", posts() == before, f"before={before} after={posts()}")
screenshot(f"{OUT}/project1111-reopened.png")
check("no_crash", app_crashes(PKG) == 0)
print(f"{sum(results)}/{len(results)} passed", flush=True)
