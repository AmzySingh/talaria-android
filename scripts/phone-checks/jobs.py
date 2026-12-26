#!/usr/bin/env python3
"""jobs.py [SCRIPT] : the jobs of list.txt as the workflow's matrix, all of them or one script's. Stops when the list or the name is wrong."""
import json
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))


def jobs(only=""):
    rows = [l.split() for l in open(os.path.join(HERE, "list.txt")) if l.strip() and not l.startswith("#")]
    names = [r[0] for r in rows]
    for name, *androids in rows:
        if names.count(name) > 1 or not androids or len(set(androids)) < len(androids) or not set(androids) <= {"34", "36.1"}: sys.exit(f"list.txt: {name} is there twice, or has a wrong Android")
        if not re.fullmatch(r"\w+", name) or not os.path.exists(os.path.join(HERE, name + ".py")): sys.exit(f"list.txt: there is no script {name}")
    if only and only not in names: sys.exit(f"no script {only!r}; there are: {' '.join(names)}")
    found = [{"script": name, "android": a} for name, *androids in rows if only in ("", name) for a in androids]
    return found or sys.exit("list.txt is empty")


if __name__ == "__main__":
    print(json.dumps(jobs(*sys.argv[1:2])))
