"""Capture fixtures from the phone via adb: screenshot PNG + uiautomator XML -> JSON snapshot.
Run only while holding the device lock (.device.lock). Browse-only intents; nothing is sent or changed.
Usage: python capture.py <name> [--settle 2.0]   (captures whatever is on screen now)
"""
import subprocess, sys, time, json, re, os
import xml.etree.ElementTree as ET
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "prototype"))
import contralto_env  # noqa: E402  (machine-specific settings: server/local.env)
ADB = contralto_env.adb_cmd(contralto_env.SERVER)
OUT = os.path.join(os.path.dirname(__file__), "..", "..", "prototype", "runs", "s3")

def adb(*a, binary=False):
    r = subprocess.run(ADB + list(a), capture_output=True, timeout=60)
    return r.stdout if binary else r.stdout.decode("utf-8", "replace")

def parse_bounds(s):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", s)
    return list(map(int, m.groups()))

def build_snapshot(xml_text, w, h):
    root = ET.fromstring(xml_text)
    nodes = []
    pkg = None
    def walk(el, parent):
        nonlocal pkg
        for ch in el:
            if ch.tag != "node": continue
            nid = len(nodes)
            l, t, r, b = parse_bounds(ch.get("bounds", "[0,0][0,0]"))
            pkg = pkg or ch.get("package")
            nodes.append(dict(id=nid, parentId=parent, text=ch.get("text") or None,
                contentDescription=ch.get("content-desc") or None, resourceId=ch.get("resource-id") or None,
                className=ch.get("class"), bounds=dict(left=l, top=t, right=r, bottom=b),
                clickable=ch.get("clickable") == "true", longClickable=ch.get("long-clickable") == "true",
                editable=ch.get("class", "").endswith("EditText"), scrollable=ch.get("scrollable") == "true",
                checked=(ch.get("checked") == "true") if ch.get("checkable") == "true" else None,
                enabled=ch.get("enabled") != "false", visibleToUser=ch.get("visible-to-user", "true") != "false"))
            walk(ch, nid)
    walk(root, -1)
    return dict(packageName=pkg or "", screenWidth=w, screenHeight=h, nodes=nodes)

def main():
    name = sys.argv[1]
    os.makedirs(OUT, exist_ok=True)
    size = adb("shell", "wm", "size")
    m = re.search(r"(\d+)x(\d+)", size.split("Override")[-1] if "Override" in size else size)
    w, h = int(m.group(1)), int(m.group(2))
    png = adb("exec-out", "screencap", "-p", binary=True)
    adb("shell", "uiautomator", "dump", "/sdcard/contralto_dump.xml")
    xml = adb("exec-out", "cat", "/sdcard/contralto_dump.xml")
    adb("shell", "rm", "/sdcard/contralto_dump.xml")
    png = png[png.index(b"\x89PNG"):]  # drop adb multi-display warning prefix
    open(os.path.join(OUT, name + ".png"), "wb").write(png)
    snap = build_snapshot(xml[xml.index("<?xml"):] if "<?xml" in xml else xml, w, h)
    json.dump(snap, open(os.path.join(OUT, name + ".json"), "w", encoding="utf-8"), ensure_ascii=False)
    print(name, w, h, len(png), "bytes png,", len(snap["nodes"]), "nodes, pkg", snap["packageName"])

if __name__ == "__main__":
    main()
