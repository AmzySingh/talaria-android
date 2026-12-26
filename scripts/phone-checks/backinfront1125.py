#!/usr/bin/env python3
"""Back in the app on the chat left open, its notice goes and it isn't unread in the list. A first install.

Worth a phone: while the app is away Android draws no frame of it, and what counts as looked at waits for one. Tests draw frames all the time.

Usage: backinfront1125.py <fifo> <fake.log> <old-staging.apk> <new-staging.apk>   (FakeHermesMain on 8642; WANT = the new version's name)
"""
import sys
import time

import notify132 as switches
import quick1120 as q
from drive import adb, add_first_agent, app_crashes, has, nodes, screen_text, shell, wait
from quick1120 import PKG, away, check, cmd, gone, launch, notices, said, to_list


def main():
    q.FIFO, q.LOG, _, new = sys.argv[1:5]
    switches.FIFO, switches.LOG = q.FIFO, q.LOG
    adb("uninstall", PKG, check=False); adb("install", new)
    shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
    launch(); add_first_agent(); wait(rid="newChat", timeout=30)
    for turn, wait_s in (("soon", 3), ("later", 40)):  # after 20 s away the app also drops its connections
        to_list(); switches.new_chat_send(f"zebra backups {turn}"); away()
        cmd("finish All backups are fine."); check(f"{turn}_notice_came", said("Done · ") is not None, notices())
        time.sleep(wait_s); launch()
        check(f"{turn}_back_on_the_chat", has(rid="composer"), screen_text())
        check(f"{turn}_its_notice_goes", gone("Done · "), notices())
        time.sleep(2); to_list(); time.sleep(2); wait(rid="newChat")
        news = [t for t in (n.get("text") or n.get("content-desc") or "" for n in nodes()) if "Finished ·" in t or "nread" in t]
        check(f"{turn}_it_is_read", not news, news)
    check("no_crash", app_crashes() == 0)
    print(f"{sum(q.res)}/{len(q.res)} passed")
    return 0 if all(q.res) else 1


if __name__ == "__main__":
    sys.exit(main())
