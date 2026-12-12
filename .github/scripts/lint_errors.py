"""Prints Android lint errors from lint-results XML files, one line each."""
import sys
import xml.etree.ElementTree as ET

out = []
for p in sys.argv[1:]:
    for i in ET.parse(p).getroot().iter("issue"):
        if i.get("severity") in ("Error", "Fatal"):
            loc = i.find("location")
            where = f"{loc.get('file', '').split('/app/')[-1]}:{loc.get('line', '')}" if loc is not None else ""
            out.append(f"{i.get('id')} {where}: {i.get('message')}"[:300])
print("\n".join(out[:20]))
