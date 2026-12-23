#!/usr/bin/env python3
"""Turn raw device dumps (prototype/runs/raw_*.json, git-ignored) into scrubbed, committable fixtures
(prototype/fixtures/*.json, ScreenSnapshot-shaped) plus fixtures/apps.json (AppEntry-shaped).

Scrubbing is deliberately blunt: anything that could be personal is replaced by a neutral placeholder.
A final audit refuses to write a file if a forbidden pattern survives.
"""
import json, os, re, sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
RUNS = os.path.join(HERE, "runs")
OUT = os.path.join(HERE, "fixtures")

# Private words (names, handles, employers, shops, own tools): one regex per line, kept out of the repository.
# See private-words.txt.example. Without the file nothing is written: the audit would be blind.
WORDS_FILE = os.path.join(HERE, "private-words.txt")


def private_words():
    try:
        lines = open(WORDS_FILE, encoding="utf-8").read().splitlines()
    except FileNotFoundError:
        sys.exit("missing prototype/private-words.txt (copy private-words.txt.example and fill it in)")
    words = [w.strip() for w in lines if w.strip() and not w.lstrip().startswith("#")]
    if not words:
        sys.exit("prototype/private-words.txt has no words")
    return words


FORBIDDEN = re.compile("|".join([r"@", r"\d{5,}", r"Gmail", r"100\.\d+\.\d+\.\d+"] + private_words()), re.I)


def load(name):
    return json.load(open(os.path.join(RUNS, f"raw_{name}.json"), encoding="utf-8"))


def renumber(snap, drop):
    """Remove nodes where drop(n) is true (with their subtrees); rebuild pre-order ids."""
    nodes = snap["nodes"]
    gone = set()
    for n in nodes:  # pre-order: parent seen before child
        if n["id"] in gone or (n["parentId"] in gone) or drop(n):
            gone.add(n["id"])
    new_id, out = {}, []
    for n in nodes:
        if n["id"] in gone:
            continue
        new_id[n["id"]] = len(out)
        m = dict(n)
        m["id"] = new_id[n["id"]]
        m["parentId"] = new_id.get(n["parentId"], -1) if n["parentId"] >= 0 else -1
        out.append(m)
    snap["nodes"] = out
    return snap


def finish(snap):
    for n in snap["nodes"]:
        for k in [k for k in n if k.startswith("_")]:
            del n[k]
    snap["capturedAtMs"] = 0
    return snap


def blank_text(n, repl="[text]"):
    for k in ("text", "contentDescription"):
        if n.get(k):
            n[k] = repl


def scrub_home(s):
    s["packageName"] = "com.example.launcher"
    s["activityName"] = "com.example.launcher.MainActivity"
    for n in s["nodes"]:
        blank_text(n)
        n["resourceId"] = None
        n["hintText"] = None
    return s


def scrub_settings_top(s):
    for n in s["nodes"]:
        # The signed-in account's name is on this screen: any text with a private word is replaced.
        if n["text"] and FORBIDDEN.search(n["text"]):
            n["text"] = "[account name]"
    return s


def scrub_settings_display(s):
    for n in s["nodes"]:
        if (n["resourceId"] or "").endswith("brightness_seekbar"):
            n["contentDescription"] = "50%"
    return s


def scrub_clock(s):
    for n in s["nodes"]:
        rid = (n["resourceId"] or "").split("/")[-1].split(":id/")[-1]
        if rid in ("alarm_list_item", "alarm_onoff_switch"):
            n["contentDescription"] = "07:00、毎日, , 編集するには、ダブルタップしてください。" if rid == "alarm_list_item" else "07:00、毎日"
        elif rid in ("alarm_list_item_bedtime", "bedtime_onoff_switch"):
            n["contentDescription"] = "23 , 07 , 毎日, OFF, 編集するには、ダブルタップしてください。" if rid.endswith("bedtime") else "23 , 07 , 毎日"
        elif rid == "alarm_item_time_evening":  # fictional times; the description carries the hour too
            n["text"] = "23:00"; n["contentDescription"] = "23 "
        elif rid == "alarm_item_time_morning":
            n["text"] = "07:00"; n["contentDescription"] = "07 "
        elif rid.startswith("alarm_item_time"):
            n["text"] = "07:00"
        elif rid == "alarm_list_alert_date":
            n["text"] = "毎日"
    return scrub_times(s)


def scrub_times(s):
    for n in s["nodes"]:
        for k in ("text", "contentDescription"):
            v = n.get(k)
            if v:
                v = re.sub(r"\d{1,2}:\d{2}", "07:00", v)
                v = re.sub(r"\d+月\d+日[月火水木金土日]曜日", "1月1日月曜日", v)
                v = re.sub(r"\d+月\d+日\([月火水木金土日]\)", "1月1日(月)", v)
                n[k] = v
    return s


def scrub_calc(s):
    return s


def scrub_chrome(s):
    for n in s["nodes"]:
        d = n["contentDescription"] or ""
        rid = n["resourceId"] or ""
        if d.endswith("、タブ") or (d.endswith("タブ") and "Example Domain" not in d and "を閉じます" not in d
                                     and "新しいタブ" not in d and "個のタブ" not in d):
            n["contentDescription"] = "[tab title]、タブ"
        if d.startswith("Example Domain") or d.startswith("「Example Domain"):
            pass
        if rid.endswith("avatar_button"):
            n["contentDescription"] = "[account]"
        if rid.endswith("tab_switcher_button"):
            n["contentDescription"] = "10 個のタブを表示"
        if n["text"] and n["text"] not in ("Example Domain", "Learn more", "example.com") and \
                not n["text"].startswith("This domain") and not n["text"].startswith("Data domain"):
            # other-language boilerplate paragraphs of example.com are public text but unneeded; keep short placeholder
            if len(n["text"]) > 30:
                n["text"] = "[paragraph]"
    # tab strip: the real tabs would be a fingerprint; keep only the first 8 tab nodes
    tabs = [n for n in s["nodes"] if (n["contentDescription"] or "").endswith(("、タブ", "選択したタブ"))]
    keep = {n["id"] for n in tabs[:6]} | {n["id"] for n in tabs if "選択" in (n["contentDescription"] or "")}
    drop_ids = {n["id"] for n in tabs} - keep
    return renumber(s, lambda n: n["id"] in drop_ids)


FIXTURES = [
    ("home_custom_launcher", "home", scrub_home),
    ("settings_top", "settings_top", scrub_settings_top),
    ("settings_display", "settings_display", scrub_settings_display),
    ("clock_alarms", "clock_alarmlist", scrub_clock),
    ("calculator", "calc", scrub_calc),
    ("chrome_example_com", "chrome_example", scrub_chrome),
]


def audit(name, snap):
    bad = []
    for n in snap["nodes"]:
        for k in ("text", "contentDescription", "resourceId", "hintText"):
            v = n.get(k)
            if v and FORBIDDEN.search(v):
                bad.append((n["id"], k, v[:60]))
    if FORBIDDEN.search(snap["packageName"] + (snap["activityName"] or "")):
        bad.append(("pkg", snap["packageName"]))
    return bad


def main():
    os.makedirs(OUT, exist_ok=True)
    for out, raw, fn in FIXTURES:
        if not os.path.exists(os.path.join(RUNS, f"raw_{raw}.json")):
            print("skip", out)
            continue
        s = load(raw)
        s = finish(fn(s))
        # drop status bar / system UI windows if any
        bad = audit(out, s)
        if bad:
            print("REFUSED", out, bad[:5])
            continue
        json.dump(s, open(os.path.join(OUT, out + ".json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
        print("wrote", out, len(s["nodes"]), "nodes")

    # apps.json (AppEntry shape; well-known apps only)
    import contralto_p0 as P
    apps = P.load_apps()
    ent = []
    for a in apps:
        if a["packageName"] in P.FIXTURE_PKGS and a.get("label"):
            ent.append({"label": a["label"], "packageName": a["packageName"],
                        "aliases": P.ALIASES.get(a["packageName"], [])})
    ent.sort(key=lambda e: e["packageName"])
    json.dump(ent, open(os.path.join(OUT, "apps.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    print("apps.json", len(ent))


if __name__ == "__main__":
    main()
