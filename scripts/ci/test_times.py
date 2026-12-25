#!/usr/bin/env python3
"""How long each test class takes, for sharing the classes out over CI's test parts (app/build.gradle.kts, TALARIA_SHARD).

Usage: python3 scripts/ci/test_times.py RUN_DIR... > scripts/ci/test-times.txt
Each RUN_DIR holds the JUnit XML of one whole CI run: gh run download RUN_ID -p 'results-*' -D RUN_DIR
With several runs, a class gets its median. Classes missing from the list still run (they go by their name), so it only
needs doing again when the parts take clearly different times.
"""
import collections, pathlib, statistics, sys, xml.etree.ElementTree as ET

times = collections.defaultdict(list)
for run in sys.argv[1:]:
    one = collections.Counter()
    for f in pathlib.Path(run).rglob("*.xml"):
        # The test cases' own times: a suite's total also counts the wait between a failure and its retry.
        for c in ET.parse(f).getroot().iter("testcase"):
            # A nested class counts with its outer class: they always run in the same part.
            one[c.get("classname").split("$")[0]] += float(c.get("time", 0))
    for name, seconds in one.items():
        times[name].append(seconds)
if not times:
    sys.exit("no test results in " + (" ".join(sys.argv[1:]) or "no folders given"))
print("# class, seconds: written by scripts/ci/test_times.py")
for name in sorted(times):
    print(name, round(statistics.median(times[name]), 1))
