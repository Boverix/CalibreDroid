"""Prints failed tests from JUnit XML files (JVM and instrumented), one line each."""
import sys
import xml.etree.ElementTree as ET

out = []
for p in sys.argv[1:]:
    for case in ET.parse(p).getroot().iter("testcase"):
        for f in case.findall("failure") + case.findall("error"):
            msg = (f.get("message") or f.text or "").strip().splitlines()[:3]
            out.append(f"{case.get('classname')}.{case.get('name')}: " + " | ".join(msg)[:300])
print("\n".join(out[:15]))
