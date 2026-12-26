#!/usr/bin/env python3
"""The home-screen widget and the Quick Settings tile.
The widget is placed from the launcher's own widget picker; the tile is added and tapped with `cmd statusbar`. Both follow
what the app does (a task that needs you, one that works, a finished one left unread), with no timer or connection of their
own. With the app lock on, both show only "Talaria", on the home screen and in Quick Settings over the lock screen.
Tags inside bottom sheets can't be seen by uiautomator: the tasks sheet is checked by its words only.

Usage: widget1111.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
"""
import os
import re
import sys
import time
import xml.etree.ElementTree as ET

from drive import (app_crashes, adb, center, dump, find, has, nodes, screenshot,
                   shell, tap, type_text, wait, add_first_agent, open_app_settings)

FIFO, LOG, OLD, NEW = sys.argv[1:5]
PKG = "app.talaria.staging"
WIDGET_ROOT_ID = f"{PKG}:id/widgetRoot"
TILE = f"{PKG}/app.talaria.home.TasksTile"
OUT = os.environ.get("OUT", ".")
PIN = "1111"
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
        if is_locked_app():  # the app lock's own screen: it's up, waiting for the PIN
            return


def is_locked_app():
    return has(rid="unlock") or has(contains="Unlock Talaria") or has(contains="Talaria is locked")


def unlock():
    for _ in range(3):
        if has(contains="Unlock Talaria") or has(contains="PIN"):
            type_text(PIN); shell("input keyevent KEYCODE_ENTER"); time.sleep(4)
        if not is_locked_app():
            return
        if has(rid="unlock"):
            tap(rid="unlock"); time.sleep(3)


def runs():
    return [l for l in open(LOG).read().splitlines() if l.startswith("RUN ")]


def hide_keyboard():
    keyboard = lambda: "mInputShown=true" in shell("dumpsys input_method")
    end = time.time() + 2
    while not keyboard():
        if time.time() > end: return
        time.sleep(0.3)
    shell("input keyevent KEYCODE_BACK"); end = time.time() + 8  # not Escape: Android 16 keeps it up on that
    while keyboard() and time.time() < end: time.sleep(0.3)


def enter_phone_pin():
    """Enter the phone PIN on Android 14's keyguard PIN pad using a single cached dump."""
    rb = dump()
    digit_coords = {}
    for ch in set(PIN):
        dn = find(text=ch, root=rb)
        if dn is not None:
            digit_coords[ch] = center(dn)
    ent = next(
        (n for n in nodes(rb) if (n.get("resource-id") or "").endswith(":id/key_enter") or (n.get("content-desc") or "") == "Enter"),
        None,
    )
    if len(digit_coords) == len(set(PIN)) and ent is not None:
        for ch in PIN:
            dx, dy = digit_coords[ch]
            shell(f"input tap {dx} {dy}"); time.sleep(0.15)
        ex, ey = center(ent)
        shell(f"input tap {ex} {ey}"); time.sleep(4)
    else:
        shell(f"input text {PIN}"); shell("input keyevent KEYCODE_ENTER"); time.sleep(4)


def to_list():
    if PKG not in shell("dumpsys activity activities | grep -m1 topResumedActivity || true"):
        launch()
    for _ in range(6):
        if has(rid="newChat"):
            return
        shell("input keyevent KEYCODE_BACK"); time.sleep(1.5)
    launch()
    for _ in range(4):
        if has(rid="newChat"):
            return
        shell("input keyevent KEYCODE_BACK"); time.sleep(1.5)


def new_chat_send(text):
    to_list(); tap(rid="newChat"); wait(rid="composer", timeout=20)
    n = len(runs()); tap(rid="composer"); type_text(text); tap(rid="send")
    end = time.time() + 20
    while len(runs()) == n and time.time() < end: time.sleep(0.3)
    hide_keyboard()


def home():
    shell("input keyevent KEYCODE_HOME"); time.sleep(2.5)


def size():
    m = re.findall(r"(\d+)x(\d+)", shell("wm size"))
    return int(m[-1][0]), int(m[-1][1])


def bounds(n):
    b = re.findall(r"\d+", n.get("bounds") or "")
    return tuple(map(int, b)) if len(b) == 4 else (0, 0, 0, 0)


def non_empty_bounds(n):
    x1, y1, x2, y2 = bounds(n)
    return x2 > x1 and y2 > y1


def widgets_section():
    out = shell("dumpsys appwidget") or ""
    placed = out.split("Widgets:", 1)[1] if "Widgets:" in out else ""
    for end in ("Hosts:", "Grants:"):
        placed = placed.split(end, 1)[0]
    return placed


def bound():
    """Staging HomeWidget really placed under 'Widgets:' (not merely listed under 'Providers:', nor another package)."""
    placed = widgets_section()
    return bool(re.search(rf"{re.escape(PKG)}/(?:app\.talaria\.home\.|\.home\.)?HomeWidget\b", placed))


def wait_bound(timeout=8):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        if bound():
            return True
        time.sleep(0.5)
    return bound()


def _is_edit_or_search(n):
    cls = n.get("class") or ""
    rid = (n.get("resource-id") or "").lower()
    return cls == "android.widget.EditText" or "search" in rid


def _find_picker_header(root):
    """Find the Talaria app row/header in the widget picker, never the search EditText."""
    for n in nodes(root):
        if _is_edit_or_search(n) or not non_empty_bounds(n):
            continue
        t = (n.get("text") or "").strip()
        d = (n.get("content-desc") or "").strip()
        if t == "Talaria" or "Talaria" in t or "Talaria" in d:
            return n
    return None


def _is_generic_preview_node(n):
    rid = (n.get("resource-id") or "").lower()
    if any(k in rid for k in ("widget_preview", "widgets_cell", "widget_cell")):
        return True
    t = (n.get("text") or "").strip()
    d = (n.get("content-desc") or "").strip()
    return bool(re.search(r"\b3\s*[×xX]\s*1\b", t) or re.search(r"\b3\s*[×xX]\s*1\b", d))


def _is_other_app_header(n):
    if _is_edit_or_search(n) or _is_generic_preview_node(n):
        return False
    rid = (n.get("resource-id") or "").lower()
    t = (n.get("text") or "").strip()
    d = (n.get("content-desc") or "").strip()
    if "talaria" in t.lower() or "talaria" in d.lower() or "what your agents need from you" in t.lower():
        return False
    if any(k in rid for k in ("app_title", "app_name", "section_header", "widgets_list_header")):
        return True
    # Plain short app title header node without widget-preview ids (e.g. "Clock", "Calendar").
    cls = (n.get("class") or "").lower()
    if t and ("textview" in cls or not cls) and not re.search(r"\b\d+\s*[×xX]\s*\d+\b", t) and t not in ("Add", "Widgets"):
        if "header" in rid or "title" in rid or (not rid and len(t.split()) <= 3):
            return True
    return False


def _talaria_picker_scope(root, header):
    """Return nodes belonging strictly to the Talaria result section in the widget picker."""
    parent_map = {child: parent for parent in root.iter("node") for child in parent}
    # 1. Look for a per-app container wrapping `header` (stops before list/scroll containers or multi-app parents).
    cur = parent_map.get(header)
    while cur is not None:
        cls = (cur.get("class") or "").lower()
        if any(k in cls for k in ("recyclerview", "listview", "scrollview")):
            break
        sub = list(cur.iter("node"))
        if any(_is_other_app_header(x) for x in sub):
            break
        if any(_is_generic_preview_node(x) or (x.get("resource-id") or "") == WIDGET_ROOT_ID for x in sub):
            return sub
        cur = parent_map.get(cur)
    # 2. Flat hierarchy fallback: nodes after `header` in document order until the next app header.
    all_nodes = nodes(root)
    try:
        idx = all_nodes.index(header)
    except ValueError:
        return []
    scoped = []
    for n in all_nodes[idx + 1:]:
        if _is_other_app_header(n):
            break
        scoped.append(n)
    return scoped


def _find_widget_preview(root):
    """Find the actual Talaria widget preview node/container in the picker (scoped to Talaria, never EditText/other apps)."""
    all_nodes = nodes(root)
    # 1. Unambiguously Talaria-identified nodes anywhere in picker: inflated widgetRoot or unique android:description.
    for n in all_nodes:
        if _is_edit_or_search(n) or not non_empty_bounds(n):
            continue
        if (n.get("resource-id") or "") == WIDGET_ROOT_ID:
            return n
    for n in all_nodes:
        if _is_edit_or_search(n) or not non_empty_bounds(n):
            continue
        t = n.get("text") or ""
        d = n.get("content-desc") or ""
        if "What your agents need from you" in t or "What your agents need from you" in d:
            return n
    # 2. Scope generic preview / cell / 3x1 matching strictly to the located Talaria result section.
    header = _find_picker_header(root)
    if header is None:
        return None
    scoped = [n for n in _talaria_picker_scope(root, header) if not _is_edit_or_search(n) and non_empty_bounds(n) and n is not header]
    for n in scoped:
        rid = (n.get("resource-id") or "").lower()
        if any(k in rid for k in ("widget_preview", "widgets_cell", "widget_cell")):
            return n
    for n in scoped:
        t = (n.get("text") or "").strip()
        d = (n.get("content-desc") or "").strip()
        if re.search(r"\b3\s*[×xX]\s*1\b", t) or re.search(r"\b3\s*[×xX]\s*1\b", d):
            return n
    return None


def _dump_picker_diag(root):
    print("widget picker diagnostic nodes:", flush=True)
    if root is not None:
        for n in nodes(root):
            t = (n.get("text") or "").strip()
            d = (n.get("content-desc") or "").strip()
            rid = (n.get("resource-id") or "").strip()
            if t or d or "widget" in rid.lower() or "talaria" in rid.lower():
                print(f"  cls={n.get('class')} rid={rid} text={t!r} desc={d!r} bounds={n.get('bounds')}", flush=True)
    print("dumpsys appwidget Widgets section:\n" + widgets_section()[:1200], flush=True)


def _hold_and_drag(x1, y1, x2, y2, hold_s=1.0, steps=8):
    """Real touch-and-hold then drag (Pixel Launcher's widget picker scrolls on `input draganddrop` without holding)."""
    shell(f"input motionevent DOWN {x1} {y1}")
    time.sleep(hold_s)
    for i in range(1, steps + 1):
        mx = x1 + (x2 - x1) * i // steps
        my = y1 + (y2 - y1) * i // steps
        shell(f"input motionevent MOVE {mx} {my}")
        time.sleep(0.08)
    shell(f"input motionevent UP {x2} {y2}")


def _add_button(root):
    """The picker's Add: a word on Android 14, only a name for a screen reader on 16."""
    n = find(text="Add", root=root)
    return n if n is not None else next((n for n in nodes(root) if (n.get("content-desc") or "").startswith("Add Talaria")), None)


def place_widget():
    """From the launcher's own picker: long-press the home screen, Widgets, search 'Talaria', add or drag the real preview."""
    w, h = size()
    last_root = None
    prev_lpt = shell("settings get secure long_press_timeout || true").strip()
    try:
        # Android 14 `input draganddrop` holds ~400 ms before dragging, which races the default 400 ms long_press_timeout
        # on an emulator; temporarily lowering to 200 ms lets Pixel Launcher reliably pick up the widget preview.
        shell("settings put secure long_press_timeout 200")
        for attempt in range(3):
            home()
            if bound():
                return True
            shell(f"input swipe {w // 2} {h // 3} {w // 2} {h // 3} 1500"); time.sleep(2)
            if not has(text="Widgets"):
                continue
            tap(text="Widgets"); time.sleep(3)
            if has(contains="Search"):
                tap(contains="Search"); time.sleep(1); type_text("Talaria"); time.sleep(2); hide_keyboard()
            root = dump()
            last_root = root
            pv = _find_widget_preview(root)
            # If the preview isn't expanded yet (only the app group header shows), tap the non-EditText header to expand.
            header = _find_picker_header(root)
            if header is not None and (pv is None or pv is header):
                hx, hy = center(header)
                shell(f"input tap {hx} {hy}"); time.sleep(2)
                root = dump()
                last_root = root
                pv = _find_widget_preview(root)
            add_btn = _add_button(root)
            if add_btn is None and pv is not None:  # Android 16's picker shows its Add button once the preview is tapped
                shell("input tap %d %d" % center(pv)); time.sleep(2)
                root = dump(); last_root = root
                add_btn, pv = _add_button(root), _find_widget_preview(root) or pv
            if add_btn is not None:
                ax, ay = center(add_btn)
                shell(f"input tap {ax} {ay}")
                if wait_bound(8):
                    home(); return True
            if pv is not None:
                x, y = center(pv)
                # Verified on Android 14 Pixel Launcher with long_press_timeout=200.
                shell(f"input draganddrop {x} {y} {w // 2} {int(h * 0.375)} 1500")
                if wait_bound(8):
                    # Dismiss Pixel Launcher's widget resize-handle overlay before reading widgetRoot.
                    shell("input keyevent KEYCODE_BACK"); time.sleep(1)
                    home(); return True
                # Secondary fallback: touch-and-hold then drag, or Add button if picker stayed open.
                _hold_and_drag(x, y, w // 2, h // 2)
                if wait_bound(8):
                    home(); return True
                # Some launchers open an "Add" action or add directly on tapping the preview.
                root2 = dump()
                last_root = root2
                add_btn2 = _add_button(root2)
                if add_btn2 is None:
                    pv2 = _find_widget_preview(root2)
                    if pv2 is not None:
                        px, py = center(pv2)
                        shell(f"input tap {px} {py}"); time.sleep(2)
                        root2 = dump()
                        last_root = root2
                        add_btn2 = _add_button(root2)
                if add_btn2 is not None:
                    ax, ay = center(add_btn2)
                    shell(f"input tap {ax} {ay}")
                if wait_bound(8):
                    home(); return True
    finally:
        shell(f"settings put secure long_press_timeout {prev_lpt if prev_lpt.isdigit() else 400}")
    _dump_picker_diag(last_root)
    home()
    return bound()


def widget_root(root=None):
    """Find the staging HomeWidget root node (app.talaria.staging:id/widgetRoot) once per dump."""
    for n in nodes(root):
        if (n.get("resource-id") or "") == WIDGET_ROOT_ID:
            return n
    return None


def subtree_text(node):
    if node is None:
        return ""
    parts = []
    for n in node.iter("node"):
        for attr in ("content-desc", "text"):
            v = (n.get(attr) or "").strip()
            if v:
                parts.append(v)
    return " | ".join(parts)


def wait_widget(pred=None, timeout=10):
    """Poll the staging widget root; return (node, content_desc, subtree_text) from a single dump."""
    end = time.monotonic() + timeout
    last = (None, "", "")
    while time.monotonic() < end:
        root = dump()
        w = widget_root(root)
        if w is not None:
            desc = (w.get("content-desc") or "").strip()
            sub = subtree_text(w)
            last = (w, desc, sub)
            if pred is None or pred(desc, sub):
                return last
        time.sleep(0.5)
    return last


def collapse():
    shell("cmd statusbar collapse"); time.sleep(1.5)


def _dump_qs_once():
    """Dump the UI tree while capturing uiautomator stdout/stderr for diagnostics."""
    out = adb(
        "shell",
        "rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml 2>&1; echo '---XML---'; cat /sdcard/ui.xml 2>/dev/null",
        check=False,
    )
    msg, _, xml_part = out.partition("---XML---")
    xml_text = xml_part.strip()
    if xml_text.startswith("<?xml") and xml_text.endswith(">"):
        try:
            return ET.fromstring(xml_text), ""
        except ET.ParseError as e:
            return None, f"XML ParseError: {e}; uiautomator: {msg.strip()[:200]}"
    return None, f"uiautomator failed: {msg.strip()[:250]}"


def _in_notification(n, parent_map):
    cur = n
    while cur is not None:
        rid = (cur.get("resource-id") or "").lower()
        if "notification" in rid:
            return True
        cur = parent_map.get(cur)
    return False


def _is_tile_container(node, screen_w, screen_h):
    """True when `node` is a recognized single-tile container (not a bare text leaf or the whole QS pager)."""
    x1, y1, x2, y2 = bounds(node)
    w, h = x2 - x1, y2 - y1
    if w <= 0 or h <= 0 or w > int(screen_w * 0.7) or h >= screen_h // 3:
        return False
    rid = (node.get("resource-id") or "").lower()
    if any(k in rid for k in ("tile_label", "tile_subtitle", "label", "subtitle", "secondary_label", "app_label")):
        return False
    if node.get("clickable") == "true":
        return True
    if re.search(r"(:id/|/|^)(qs_)?tile($|_container|_view|_layout)", rid):
        return True
    return False


def _find_talaria_tile(root, screen_w, screen_h):
    """Find the complete Talaria Quick Settings tile container/subtree only (never a bare label leaf, notifications, or other tiles)."""
    parent_map = {child: parent for parent in root.iter("node") for child in parent}
    candidates = []
    for n in nodes(root):
        if (n.get("package") or "") != "com.android.systemui":
            continue
        if _in_notification(n, parent_map):
            continue
        t = (n.get("text") or "").strip()
        d = (n.get("content-desc") or "").strip()
        if t == "Talaria" or re.search(r"\bTalaria\b", d):
            candidates.append(n)
    for n in candidates:
        # Climb to a verified complete tile container (never fall back to a bare label leaf that omits subtitle siblings).
        cur = n
        tile = None
        while cur is not None:
            if _is_tile_container(cur, screen_w, screen_h):
                tile = cur
                break
            cur = parent_map.get(cur)
        if tile is None:
            continue
        sub = subtree_text(tile)
        if "Talaria" in sub:
            return tile, sub
    return None, ""


def _parse_qstile_state(out, tile_component):
    """Extract live label/secondaryLabel/contentDescription/stateDescription for `custom(<tile_component>)` from SystemUI QSTileHost dump."""
    if not out or not tile_component:
        return None, "empty QSTileHost dump"
    spec = f"custom({tile_component})"

    def _is_other_tile_boundary(text):
        for m_c in re.finditer(r"custom\([^)]+\)", text):
            if m_c.group(0) != spec:
                return True
        m_sp = re.search(r"\bspec=([^\s,\]]+)", text)
        if m_sp and m_sp.group(1) != spec:
            return True
        if re.search(r"\b(?:CustomTile|TileImpl|QSTile)\b", text) and spec not in text:
            return True
        stripped = text.strip()
        if stripped and not text[:1].isspace() and stripped.endswith(":") and spec not in text:
            return True
        return False

    lines = out.splitlines()
    state_line = None
    for i, line in enumerate(lines):
        if spec not in line or _is_other_tile_boundary(line):
            continue
        if "State[" in line:
            state_line = line
            break
        for j in range(i + 1, min(i + 4, len(lines))):
            nxt = lines[j]
            # Check tile/component boundaries BEFORE accepting any State[ line.
            if _is_other_tile_boundary(nxt):
                break
            if "State[" in nxt:
                state_line = nxt
                break
        if state_line is not None:
            break
    if state_line is None:
        return None, f"{spec} not found in QSTileHost dump"
    m_inner = re.search(r"State\[(.*)\]", state_line)
    if not m_inner:
        return None, f"malformed State block for {spec}"
    inner = m_inner.group(1)
    # Match each known QSTile.State key up to the next `, key=` / `,key=` token or end of State[...].
    fields = {}
    for k in ("label", "secondaryLabel", "contentDescription", "stateDescription", "state"):
        m = re.search(rf"(?:^|,)\s*{k}=(.*?)(?=,\s*[a-zA-Z][a-zA-Z0-9_]*=|$)", inner)
        if m:
            v = m.group(1).strip()
            if v and v != "null":
                fields[k] = v
    if "label" not in fields:
        return None, f"{spec} State has no label ({state_line.strip()[:180]})"
    parts = [fields[k] for k in ("label", "secondaryLabel", "contentDescription", "stateDescription") if k in fields]
    return " | ".join(parts), ""


def _read_tile_from_dumpsys():
    out = shell("dumpsys activity service com.android.systemui/.SystemUIService QSTileHost") or ""
    text, err = _parse_qstile_state(out, TILE)
    if text is not None:
        return text, ""
    # Fallback to full SystemUIService dump filtered around TasksTile if QSTileHost sub-arg isn't supported.
    out2 = shell(f"dumpsys activity service com.android.systemui/.SystemUIService | grep -A3 -F 'custom({TILE})'") or ""
    text2, err2 = _parse_qstile_state(out2, TILE)
    if text2 is not None:
        return text2, ""
    return None, err2 or err


def read_tile(shot=None, pages=4):
    """Expand Quick Settings, locate only the Talaria tile via UI dump (with strict SystemUI QSTileHost fallback when animations block uiautomator).

    Returns (None, error) on failure so callers NEVER mistake a failed/empty dump for a privacy pass.
    """
    w, h = size()
    last_err = "Talaria tile not found"
    for reopen in range(2):
        shell("cmd statusbar expand-settings"); time.sleep(2.5)
        root = None
        for _ in range(3):
            root, err = _dump_qs_once()
            if root is not None:
                break
            last_err = err
            print(f"read_tile dump retry (reopen {reopen}): {err}", flush=True)
            time.sleep(1.0)
        if root is None:
            # Animating notification countdowns can block uiautomator idle state; read SystemUI's live QSTile.State directly.
            if shot:
                screenshot(shot)
            ds_text, ds_err = _read_tile_from_dumpsys()
            if ds_text is not None:
                return ds_text, ""
            last_err = f"{last_err}; dumpsys: {ds_err}"
            collapse()
            continue

        # Check current page, then swipe left across remaining pages, then swipe right back past start.
        def check_page(r):
            tile, sub = _find_talaria_tile(r, w, h)
            if tile is not None:
                if shot:
                    screenshot(shot)
                return sub
            return None

        found = check_page(root)
        if found is not None:
            return found, ""

        y = int(h * 0.35)
        swipes = (
            [(int(w * 0.8), int(w * 0.2))] * (pages - 1)
            + [(int(w * 0.2), int(w * 0.8))] * pages
        )
        dump_broken = False
        for sx, ex in swipes:
            shell(f"input swipe {sx} {y} {ex} {y} 300"); time.sleep(1.0)
            r, err = _dump_qs_once()
            if r is None:
                last_err = err
                print(f"read_tile page dump failed: {err}", flush=True)
                dump_broken = True
                break
            found = check_page(r)
            if found is not None:
                return found, ""
        # Before collapsing, try SystemUI's live QSTile.State directly for this exact TasksTile component.
        ds_text, ds_err = _read_tile_from_dumpsys()
        if ds_text is not None:
            if shot:
                screenshot(shot)
            return ds_text, ""
        last_err = f"{last_err if dump_broken else 'Talaria tile not found on any QS page'}; dumpsys: {ds_err}"
        collapse()
    if shot:
        screenshot(shot)
    return None, last_err


pin_set = False
tile_added_cmd = False

try:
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

    # 1. Placed from the launcher's picker: nothing new, wings folded.
    placed = place_widget()
    check("widget_placed", placed)
    screenshot(f"{OUT}/w118-placed.png")
    if placed:
        w_node, w_desc, _ = wait_widget(lambda d, _: "Nothing new" in d, timeout=10)
        check("nothing_new", w_node is not None and "Nothing new" in w_desc, w_desc or "widgetRoot not found")
    else:
        check("nothing_new", False, "widget not placed")

    shell(f"cmd statusbar add-tile {TILE}"); tile_added_cmd = True; time.sleep(2)
    q, qerr = read_tile(); collapse()
    check("tile_added", q is not None and "Talaria" in q, q or qerr)

    # 2. A task asks for approval: the widget and the tile say so, without the chat's words.
    launch(); new_chat_send("restart the web server please")
    cmd("approval"); wait(rid="approvalCard", timeout=30)
    home(); time.sleep(2)
    screenshot(f"{OUT}/w118-needs-you.png")
    w_review = None
    if placed:
        w_review, w_desc, w_sub = wait_widget(lambda d, _: "1 needs you" in d, timeout=10)
        check("widget_review", w_review is not None and "1 needs you" in w_desc and "review" not in w_desc, w_desc or "widgetRoot not found")
        check("widget_no_words", w_review is not None and "web server" not in w_sub.lower() and "nginx" not in w_sub.lower(), w_sub or "widgetRoot not found")
    else:
        check("widget_review", False, "widget not placed")
        check("widget_no_words", False, "widget not placed")
    q, qerr = read_tile(shot=f"{OUT}/w118-tile.png")
    check("tile_review", q is not None and "1 needs you" in q, q or qerr)
    collapse()

    # 3. The tile opens what it announces: one task, so its chat, though the list was the last screen. Several: jobs1123.py.
    launch(); to_list(); home()
    shell(f"cmd statusbar click-tile {TILE}"); time.sleep(4)
    check("tile_opens_the_chat", has(rid="approvalCard") and has(rid="composer"))
    screenshot(f"{OUT}/w118-tile-opened.png")
    shell("input keyevent KEYCODE_BACK"); time.sleep(1.5)

    # 4. The widget's tap opens the same chat, also from the list (tap cached staging widgetRoot directly).
    home()
    if placed:
        w_tap, w_desc, _ = wait_widget(lambda d, _: "1 needs you" in d, timeout=10)
        if w_tap is not None:
            wx, wy = center(w_tap)
            shell(f"input tap {wx} {wy}"); time.sleep(4)
            check("widget_opens_the_chat", has(rid="approvalCard") and has(rid="composer"))
            shell("input keyevent KEYCODE_BACK"); time.sleep(1.5)
        else:
            check("widget_opens_the_chat", False, w_desc or "widgetRoot not found")
    else:
        check("widget_opens_the_chat", False, "widget not placed")

    # 5. Approved, then leave chat to list before finishing while away: one chat to read, wings open.
    to_list(); tap(contains="restart the web server"); wait(rid="approvalCard", timeout=20); tap(rid="choice-once"); time.sleep(2)
    to_list()
    home(); cmd("finish The web server is back."); time.sleep(4)
    screenshot(f"{OUT}/w118-to-read.png")
    if placed:
        w_node, w_desc, _ = wait_widget(lambda d, _: "1 to read" in d, timeout=10)
        check("widget_to_read", w_node is not None and "1 to read" in w_desc and "review" not in w_desc, w_desc or "widgetRoot not found")
    else:
        check("widget_to_read", False, "widget not placed")

    # 6. App lock on: generic on the home screen and in Quick Settings, also over the lock screen.
    launch(); to_list()
    shell(f"locksettings set-pin {PIN}"); pin_set = True
    open_app_settings(); tap(rid="appLockSwitch"); time.sleep(2)
    home(); time.sleep(2)
    screenshot(f"{OUT}/w118-locked-home.png")
    if placed:
        w_node, w_desc, w_sub = wait_widget(lambda d, _: d == "Talaria", timeout=10)
        check("locked_widget_generic",
              w_node is not None and w_desc == "Talaria" and "needs you" not in w_sub.lower() and "to read" not in w_sub.lower(),
              w_sub or "widgetRoot not found")
    else:
        check("locked_widget_generic", False, "widget not placed")
    q, qerr = read_tile(); collapse()
    check("locked_tile_generic",
          q is not None and "Talaria" in q and "needs you" not in q.lower() and "to read" not in q.lower(),
          q or qerr)
    shell("input keyevent KEYCODE_SLEEP"); time.sleep(2); shell("input keyevent KEYCODE_WAKEUP"); time.sleep(2)
    q, qerr = read_tile(shot=f"{OUT}/w118-lockscreen-qs.png"); collapse()
    check("lockscreen_tile_generic",
          q is not None and "Talaria" in q and "needs you" not in q.lower() and "to read" not in q.lower(),
          q or qerr)
    shell("input keyevent KEYCODE_MENU"); time.sleep(1.5); enter_phone_pin()

    # 7. App lock off again: the counts come back.
    launch(); unlock()
    to_list(); open_app_settings(); tap(rid="appLockSwitch"); time.sleep(2)
    if has(text="Confirm it's you") or has(contains="PIN"):
        shell(f"input text {PIN}"); shell("input keyevent KEYCODE_ENTER"); time.sleep(3)
    shell(f"locksettings clear --old {PIN}"); pin_set = False
    home(); time.sleep(2)
    if placed:
        w_node, w_desc, _ = wait_widget(lambda d, _: "1 to read" in d, timeout=10)
        check("unlocked_counts_back", w_node is not None and "1 to read" in w_desc, w_desc or "widgetRoot not found")
    else:
        check("unlocked_counts_back", False, "widget not placed")
    screenshot(f"{OUT}/w118-unlocked.png")
finally:
    try:
        collapse()
    except Exception:
        pass
    if pin_set:
        try:
            adb("shell", f"locksettings clear --old {PIN}", check=False)
        except Exception:
            pass
    if tile_added_cmd:
        try:
            adb("shell", f"cmd statusbar remove-tile {TILE}", check=False)
        except Exception:
            pass

check("no_crash", app_crashes(PKG) == 0)
print(f"{sum(res)}/{len(res)} passed", flush=True)
