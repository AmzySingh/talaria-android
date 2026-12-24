#!/usr/bin/env python3
"""Tests that failed and then passed on a retry (the test-retry plugin keeps both runs in the results).

Lists them, and fails when there are more than FLAKY_BUDGET (default 3): a retry that hides a real race in sending
would otherwise pass in silence. Usage: python3 scripts/flaky.py [results dir]
"""
import glob, os, sys, xml.etree.ElementTree as ET

results = sys.argv[1] if len(sys.argv) > 1 else "app/build/test-results/testDebugUnitTest"
budget = int(os.environ.get("FLAKY_BUDGET", "3"))
files = glob.glob(os.path.join(results, "*.xml"))
if not files:
    print("no test results in", results); sys.exit(1)  # nothing found is never "nothing flaky"
# Each attempt is its own <testcase> while test-retry's mergeReruns stays off (the default): keep it off.
runs = {}
for f in files:
    for c in ET.parse(f).getroot().iter("testcase"):
        name = c.get("classname", "") + "." + c.get("name", "")
        failed = c.find("failure") is not None or c.find("error") is not None
        runs.setdefault(name, []).append(failed)
flaky = sorted(n for n, r in runs.items() if any(r) and not r[-1])
broken = sorted(n for n, r in runs.items() if r[-1])
for n in flaky:
    print("FLAKY (passed only on a retry):", n)
print(f"flaky {len(flaky)} (budget {budget}), still failing {len(broken)}")
sys.exit(1 if len(flaky) > budget or broken else 0)
