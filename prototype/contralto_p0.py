#!/usr/bin/env python3
"""Contralto P0: PC-side ADB prototype of the no-model "tier 0" path.

Subcommands
  apps                 build prototype/runs/apps.json (launchable apps + device-locale labels)
  dump [out.json]      capture the current screen as ScreenSnapshot-shaped JSON
  resolve "<command>"  resolve a command against the live screen (no execution unless --exec)
  run [--ids 1-8]      run the command set from commands.py on the phone (takes the device lock)

Stdlib only. ADB timing is NOT representative of on-device speed.
"""
import argparse, threading, concurrent.futures as cf, json, os, re, subprocess, sys, tempfile, time, unicodedata
import xml.etree.ElementTree as ET

HERE = os.path.dirname(os.path.abspath(__file__))
RUNS = os.path.join(HERE, "runs")
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import contralto_env  # noqa: E402  (machine-specific settings: prototype/local.env)
ADB = contralto_env.PROTOTYPE.get("CONTRALTO_ADB", "adb")
SERIAL = contralto_env.PROTOTYPE.need("ANDROID_SERIAL")
AAPT2 = contralto_env.PROTOTYPE.get("CONTRALTO_AAPT2", "aapt2")
LOCK = contralto_env.PROTOTYPE.get("CONTRALTO_LOCK") or os.path.join(contralto_env.ROOT, ".device.lock")

# --------------------------------------------------------------------------- adb

def adb(*args, timeout=60, binary=False):
    """Run adb; returns (stdout, elapsed_ms)."""
    t = time.perf_counter()
    p = subprocess.run([ADB, "-s", SERIAL, *args], capture_output=True, timeout=timeout)
    ms = (time.perf_counter() - t) * 1000
    out = p.stdout if binary else p.stdout.decode("utf-8", "replace")
    return out, ms


def sh(cmd, **kw):
    return adb("shell", cmd, **kw)


class DeviceLock:
    """mkdir-based lock shared with other squads. Hold for one batch only."""
    def __enter__(self):
        deadline = time.time() + 15 * 60
        while True:
            try:
                os.mkdir(LOCK)
                return self
            except FileExistsError:
                if time.time() > deadline:
                    raise RuntimeError("device lock not available after 15 min")
                time.sleep(10)

    def __exit__(self, *a):
        try:
            os.rmdir(LOCK)
        except OSError:
            pass


# --------------------------------------------------------------------------- text folding

def kata2hira(s):
    return "".join(chr(ord(c) - 0x60) if "\u30a1" <= c <= "\u30f6" else c for c in s)


_PUNCT = re.compile(r"[\s\u3000「」『』“”\"'`、。,.!?！？・\-_/:：()（）\[\]【】]+")


def fold(s):
    """NFKC (full/half width, ｶﾅ), lower-case, katakana->hiragana, drop spaces/punctuation."""
    s = unicodedata.normalize("NFKC", s or "").lower()
    s = kata2hira(s)
    return _PUNCT.sub("", s)


# --------------------------------------------------------------------------- screen capture

BOUNDS = re.compile(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]")


def b(v):
    return v == "true"


def parse_dump(xml_text):
    """uiautomator XML -> (nodes shaped like Contracts.kt UiNode, rotation)."""
    i = xml_text.find("<?xml")
    j = xml_text.rfind("</hierarchy>")
    if i < 0 or j < 0:
        raise ValueError("no hierarchy in dump: " + xml_text[:200])
    root = ET.fromstring(xml_text[i:j + len("</hierarchy>")])
    nodes = []

    def walk(el, parent):
        for ch in el:
            if ch.tag != "node":
                continue
            a = ch.attrib
            m = BOUNDS.match(a.get("bounds", ""))
            l, t, r, bt = map(int, m.groups()) if m else (0, 0, 0, 0)
            nid = len(nodes)
            nodes.append({
                "id": nid, "parentId": parent,
                "text": a.get("text") or None,
                "contentDescription": a.get("content-desc") or None,
                "hintText": None,
                "resourceId": a.get("resource-id") or None,
                "className": a.get("class") or None,
                "bounds": {"left": l, "top": t, "right": r, "bottom": bt},
                "clickable": b(a.get("clickable")),
                "longClickable": b(a.get("long-clickable")),
                "editable": (a.get("class") or "").endswith("EditText"),
                "scrollable": b(a.get("scrollable")),
                "checked": b(a.get("checked")) if b(a.get("checkable")) else None,
                "enabled": b(a.get("enabled")),
                "visibleToUser": a.get("visible-to-user", "true") == "true",
                "_pkg": a.get("package"),
                "_selected": b(a.get("selected")),
            })
            walk(ch, nid)

    walk(root, -1)
    return nodes, root.attrib.get("rotation")


_size_cache = {}


def screen_size():
    if "s" not in _size_cache:
        out, _ = sh("wm size")
        m = re.search(r"(\d+)x(\d+)", out.splitlines()[0] if "Override" not in out else out.split("Override")[0])
        _size_cache["s"] = (int(m.group(1)), int(m.group(2)))
    return _size_cache["s"]


def foreground():
    out, ms = sh("dumpsys activity activities | grep -E 'topResumedActivity|mResumedActivity' | head -2")
    m = re.search(r"u0 ([\w.]+)/([\w.$]+)", out)
    return (m.group(1), m.group(2)) if m else (None, None), ms


def capture(retries=2):
    """Returns (snapshot dict, dump_ms). Snapshot matches ScreenSnapshot (extra keys prefixed _)."""
    last = None
    for _ in range(retries + 1):
        t = time.perf_counter()
        out, _ = adb("exec-out", "uiautomator dump /dev/tty", timeout=40)
        dump_ms = (time.perf_counter() - t) * 1000
        try:
            nodes, rot = parse_dump(out)
            break
        except Exception as e:  # null root node, transient
            last = e
            time.sleep(0.7)
    else:
        raise RuntimeError(f"dump failed: {last}")
    (pkg, act), _ = foreground()
    w, h = screen_size()
    snap = {
        "packageName": pkg or (nodes[0]["_pkg"] if nodes else ""),
        "activityName": act,
        "screenWidth": w, "screenHeight": h,
        "nodes": nodes, "secure": False,
        "capturedAtMs": int(time.time() * 1000),
    }
    return snap, dump_ms


def empty_snapshot():
    (pkg, act), _ = foreground()
    w, h = screen_size()
    return {"packageName": pkg or "", "activityName": act, "screenWidth": w, "screenHeight": h,
            "nodes": [], "secure": False, "capturedAtMs": int(time.time() * 1000)}


def strip_private(snap):
    s = dict(snap)
    s["nodes"] = [{k: v for k, v in n.items() if not k.startswith("_")} for n in snap["nodes"]]
    return s


# --------------------------------------------------------------------------- apps

# Well-known system/Google/Samsung/generic popular packages: the only ones that go into fixtures/apps.json.
FIXTURE_PKGS = [
    "com.android.chrome", "com.android.settings", "com.android.vending", "com.google.android.apps.maps",
    "com.google.android.youtube", "com.sec.android.app.clockpackage", "com.sec.android.app.popupcalculator",
    "com.sec.android.app.camera", "com.sec.android.app.myfiles", "com.sec.android.gallery3d",
    "com.samsung.android.dialer", "com.samsung.android.app.contacts", "com.samsung.android.calendar",
    "com.google.android.calendar", "com.google.android.apps.photos", "com.google.android.gm",
    "com.google.android.apps.messaging", "com.google.android.apps.tachyon", "com.google.android.apps.docs",
    "com.google.android.googlequicksearchbox",
    "com.sec.android.app.sbrowser", "com.sec.android.app.voicenote", "com.sec.android.app.samsungapps",
    "com.samsung.android.bixby.agent", "com.samsung.android.app.interpreter", "com.samsung.android.oneconnect",
    # Preinstalled / store apps only: third-party apps someone happened to install would describe that person.
]
# Other installed apps with a YouTube-like label, comma-separated package names (for the ambiguity test only).
EXTRA_PKGS = [p.strip() for p in os.environ.get("CONTRALTO_EXTRA_PKGS", "").split(",") if p.strip()]


def build_apps(limit_mb=None, only=None):
    """Launchable components + labels from base APKs (device locale ja-JP)."""
    os.makedirs(RUNS, exist_ok=True)
    out, _ = sh("cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER")
    comps = {}
    for line in out.splitlines():
        line = line.strip()
        if re.match(r"^[\w.]+/[\w.$]+$", line):
            pkg, act = line.split("/")
            if act.startswith("."):
                act = pkg + act
            comps.setdefault(pkg, []).append(act)
    tmp = tempfile.mkdtemp(prefix="contralto_apk_")
    cache_path = os.path.join(RUNS, "apps.json")
    cache = {}
    if os.path.exists(cache_path):
        cache = {a["packageName"]: a for a in json.load(open(cache_path, encoding="utf-8"))}

    lock = threading.Lock()
    res = {}

    def flush():
        with lock:
            json.dump(sorted(res.values(), key=lambda r: r["packageName"]),
                      open(cache_path, "w", encoding="utf-8"), ensure_ascii=False, indent=1)

    def one(pkg):
        if pkg in cache and cache[pkg].get("label") and False:
            r = cache[pkg]
        else:
            label, src = None, "none"
            try:
                base = sh(f"pm path {pkg}")[0].splitlines()
                base = [l[8:].strip() for l in base if l.startswith("package:")]
                if base and not pkg.startswith("org.chromium.webapk"):
                    size = int((sh(f"stat -c %s {base[0]}")[0].strip() or "0"))
                    if size > (limit_mb or 150) * 1024 * 1024:
                        src = f"skipped-{size >> 20}MB"
                    else:
                        local = os.path.join(tmp, pkg + ".apk")
                        subprocess.run([ADB, "-s", SERIAL, "pull", base[0], local], capture_output=True, timeout=150)
                        if os.path.exists(local):
                            rr = subprocess.run([AAPT2, "dump", "badging", local], capture_output=True, timeout=120)
                            txt = rr.stdout.decode("utf-8", "replace").replace("\r", "")
                            for key in ("application-label-ja-JP", "application-label-ja", "application-label"):
                                m = re.search(r"^" + key + r":'(.*)'$", txt, re.M)
                                if m:
                                    label, src = m.group(1), key
                                    break
                            os.remove(local)
            except Exception as ex:
                src = "error:" + type(ex).__name__
            r = {"label": label, "packageName": pkg, "component": comps[pkg][0], "components": comps[pkg],
                 "labelSource": src, "aliases": []}
        res[pkg] = r
        flush()
        return r

    todo = [p for p in sorted(comps) if only is None or p in only]
    for p in comps:
        if p not in todo:
            res[p] = {'label': None, 'packageName': p, 'component': comps[p][0], 'components': comps[p], 'labelSource': 'not-fetched', 'aliases': []}
    with cf.ThreadPoolExecutor(6) as ex:
        list(ex.map(one, todo))
    return sorted(res.values(), key=lambda r: r["packageName"])


# ja labels read from the split_config.ja.apk string resources (base-APK labels are the English default for
# Google apps shipped as split APKs). Verified: strings exist in the ja split; launcher text itself not verified.
LABEL_OVERRIDES = {
    "com.google.android.apps.messaging": "メッセージ", "com.google.android.apps.photos": "フォト",
    "com.google.android.calendar": "カレンダー", "com.google.android.apps.docs": "ドライブ",
    "com.android.chrome": "Chrome",  # base APK >150MB, not pulled; label assumed (ja split has no app name)
}


def load_apps():
    p = os.path.join(RUNS, "apps.json")
    if not os.path.exists(p):
        return build_apps(only=set(FIXTURE_PKGS + EXTRA_PKGS))
    apps = json.load(open(p, encoding="utf-8"))
    for a in apps:
        if a["packageName"] in LABEL_OVERRIDES:
            a["label"] = LABEL_OVERRIDES[a["packageName"]]
    return apps


# Phone-specific spoken aliases (hand-written from observation; see RESULTS.md).
ALIASES = {
    "com.android.chrome": ["くろーむ", "ぐーぐるくろーむ", "ぶらうざ"],
    "com.android.vending": ["ぷれいすとあ", "ぐーぐるぷれい", "ぷれいすとあ", "ぷれいすとあ"],
    "com.android.settings": ["せってい", "設定"],
    "com.sec.android.app.clockpackage": ["とけい", "時計", "あらーむ", "くろっく"],
    "com.sec.android.app.popupcalculator": ["でんたく", "電卓", "けいさんき", "計算機", "かりきゅれーたー"],
    "com.sec.android.app.camera": ["かめら"],
    "com.google.android.youtube": ["ゆーちゅーぶ", "youtube"],
    "com.google.android.apps.maps": ["ちず", "地図", "まっぷ", "ぐーぐるまっぷ", "maps"],
    "com.sec.android.app.myfiles": ["ふぁいる", "ふぁいるまねーじゃー"],
    "com.google.android.apps.messaging": ["さんぶんえすえむえす", "えすえむえす"],
    "com.google.android.apps.photos": ["ぐーぐるふぉと"],
    "com.sec.android.gallery3d": ["がぞう", "画像", "しゃしん", "写真", "あるばむ"],
}


# --------------------------------------------------------------------------- resolver (tier 0, rules only)

OPEN_VERBS = r"(?:を|は)?(?:ひらいて|開いて|開く|開け|あけて|起動して|起動|きどうして|立ち上げて|たちあげて|表示して|ひらく)$"
TAP_VERBS = r"(?:を|は)?(?:おして|押して|押す|タップして|タップ|たっぷ|クリックして|クリック|選んで|えらんで)$"
BACK = {"もどって", "戻って", "戻る", "もどる", "バック", "ばっく", "前の画面", "ひとつ戻って", "一つ戻って"}
HOME = {"ホームに戻って", "ホームにもどって", "ホーム", "ホーム画面", "ホーム画面に戻って", "ホームへ戻って", "ホームに行って"}
SCROLL_RE = re.compile(r"^(上|下|うえ|した|左|右)(に|へ|まで)?(スクロール|すくろーる)(して)?$")
SCROLL_PLAIN = re.compile(r"^(スクロール|すくろーる)(して)?(下|上)?$")
# Spoken names for screen elements whose label is a symbol (calculator keys etc.). Phone-specific alias table.
SCREEN_ALIASES = {
    "ぷらす": "+", "たす": "+", "まいなす": "−", "ひく": "−", "かける": "×", "わる": "÷",
    "いこーる": "=", "くりあ": "C", "ぜろ": "0", "れい": "0", "いち": "1", "に": "2", "さん": "3",
    "よん": "4", "ご": "5", "ろく": "6", "なな": "7", "はち": "8", "きゅう": "9",
    "一": "1", "二": "2", "三": "3", "四": "4", "五": "5", "六": "6", "七": "7", "八": "8", "九": "9", "〇": "0",
    "ばっくすぺーす": "バックスペース", "りれき": "履歴",
}
SUFFIX_APP = re.compile(r"(アプリ|あぷり)$")


class Result:
    def __init__(self, kind, **kw):
        self.kind = kind  # launch | tap | back | home | scroll | brain
        self.__dict__.update(kw)

    def d(self):
        return dict(self.__dict__)


def _vis(n, sw, sh_):
    bd = n["bounds"]
    return (n["visibleToUser"] and bd["right"] > bd["left"] and bd["bottom"] > bd["top"]
            and bd["right"] > 0 and bd["bottom"] > 0 and bd["left"] < sw and bd["top"] < sh_)


def clickable_target(nodes, n):
    """Nearest clickable ancestor-or-self (enabled)."""
    cur = n
    while cur is not None:
        if cur["clickable"] and cur["enabled"]:
            return cur
        cur = nodes[cur["parentId"]] if cur["parentId"] >= 0 else None
    return None


def match_app(target, apps, use_alias):
    ft = fold(SUFFIX_APP.sub("", target.strip()))
    if not ft:
        return None, "empty"
    exact, contains, via_alias = [], [], []
    for a in apps:
        lab = fold(a.get("label") or "")
        if lab and lab == ft:
            exact.append(a)
        elif lab and len(ft) >= 2 and ft in lab:
            contains.append(a)
        if use_alias and ft in [fold(x) for x in ALIASES.get(a["packageName"], [])]:
            via_alias.append(a)
    for tier, c in (("exact", exact), ("alias", via_alias), ("contains", contains)):
        if len(c) == 1:
            return c[0], tier
        if len(c) > 1:
            pk = sorted(x["packageName"] for x in c)
            return None, f"ambiguous_app:{tier}:{','.join(pk)}"
    return None, "no_app"


def match_screen(target, snap):
    nodes = snap["nodes"]
    sw, sh_ = snap["screenWidth"], snap["screenHeight"]
    ft = fold(target)
    if not ft:
        return None, "empty"
    exact, contains = [], []
    for n in nodes:
        if n.get("_pkg") == "com.android.systemui" or not _vis(n, sw, sh_):
            continue
        for s in (n["text"], n["contentDescription"]):
            fs = fold(s or "")
            if not fs:
                continue
            if fs == ft:
                exact.append(n); break
            if len(ft) >= 2 and ft in fs:
                contains.append(n); break
    for tier, c in (("exact", exact), ("contains", contains)):
        targets = {}
        for n in c:
            t = clickable_target(nodes, n)
            if t is not None:
                targets[t["id"]] = (t, n)
        if len(targets) == 1:
            t, n = next(iter(targets.values()))
            return t, tier
        if len(targets) > 1:
            return None, f"ambiguous_screen:{tier}:{len(targets)}"
        if c:
            return None, f"matched_not_clickable:{tier}"
    return None, "no_screen_match"


def match_screen_a(target, snap, use_alias):
    node, why = match_screen(target, snap)
    if node is None and use_alias:
        sym = SCREEN_ALIASES.get(fold(target)) or SCREEN_ALIASES.get(target)
        if sym:
            node, why2 = match_screen(sym, snap)
            if node:
                return node, "alias->" + sym + ":" + why2
    return node, why


def resolve(command, snap, apps, use_alias=True):
    """Pure function: command + screen + apps -> Result. This is what the resolver squad ports."""
    c = unicodedata.normalize("NFKC", command).strip()
    c = re.sub(r"[。．.!！?？]+$", "", c)
    cf_ = fold(c)
    if fold("ホームに戻って") == cf_ or cf_ in {fold(x) for x in HOME}:
        return Result("home", why="home phrase")
    if cf_ in {fold(x) for x in BACK}:
        return Result("back", why="back phrase")
    m = SCROLL_RE.match(c.replace(" ", ""))
    if m:
        d = {"上": "UP", "うえ": "UP", "下": "DOWN", "した": "DOWN", "左": "LEFT", "右": "RIGHT"}[m.group(1)]
        return Result("scroll", direction=d, why="scroll phrase")
    m = SCROLL_PLAIN.match(c.replace(" ", ""))
    if m:
        return Result("scroll", direction="UP" if m.group(3) == "上" else "DOWN", why="scroll plain")

    mo = re.search(r"^(.*?)" + OPEN_VERBS, c)
    mt = re.search(r"^(.*?)" + TAP_VERBS, c)
    if mo and mo.group(1).strip():
        target = mo.group(1).strip()
        verb = "open"
    elif mt and mt.group(1).strip():
        target = mt.group(1).strip()
        verb = "tap"
    else:
        return Result("brain", why="no verb pattern")
    target = re.sub(r"^[「『\"']|[」』\"']$", "", target).strip()

    if verb == "open":
        app, why_a = match_app(target, apps, use_alias)
        if app:
            return Result("launch", package=app["packageName"], component=app.get("component"),
                          label=app.get("label"), target=target, why="app " + why_a)
        node, why_s = match_screen_a(target, snap, use_alias)
        if node:
            return Result("tap", nodeId=node["id"], x=(node["bounds"]["left"] + node["bounds"]["right"]) // 2,
                          y=(node["bounds"]["top"] + node["bounds"]["bottom"]) // 2, target=target,
                          why="screen " + why_s)
        return Result("brain", target=target, why=f"open: app={why_a}; screen={why_s}")
    node, why_s = match_screen_a(target, snap, use_alias)
    if node:
        return Result("tap", nodeId=node["id"], x=(node["bounds"]["left"] + node["bounds"]["right"]) // 2,
                      y=(node["bounds"]["top"] + node["bounds"]["bottom"]) // 2, target=target,
                      why="screen " + why_s)
    return Result("brain", target=target, why=f"tap: screen={why_s}")


# --------------------------------------------------------------------------- execution

def execute(res, snap):
    """Returns action_ms."""
    if res.kind == "launch":
        comp = res.component if "/" in res.component else f"{res.package}/{res.component}"
        out, ms = sh(f"am start -n '{comp}' 2>&1")
        if "Error" in out:
            raise RuntimeError("am start: " + out.strip()[:200])
        return ms
    if res.kind == "tap":
        return sh(f"input tap {res.x} {res.y}")[1]
    if res.kind == "back":
        return sh("input keyevent KEYCODE_BACK")[1]
    if res.kind == "home":
        return sh("input keyevent KEYCODE_HOME")[1]
    if res.kind == "scroll":
        sw, sh_ = snap["screenWidth"], snap["screenHeight"]
        sc = [n for n in snap["nodes"] if n["scrollable"] and _vis(n, sw, sh_)
              and n.get("_pkg") != "com.android.systemui"]
        if sc:
            n = max(sc, key=lambda n: (n["bounds"]["right"] - n["bounds"]["left"]) * (n["bounds"]["bottom"] - n["bounds"]["top"]))
            bd = n["bounds"]
        else:
            bd = {"left": 0, "top": 0, "right": sw, "bottom": sh_}
        cx, cy = (bd["left"] + bd["right"]) // 2, (bd["top"] + bd["bottom"]) // 2
        hh, hw = (bd["bottom"] - bd["top"]) // 4, (bd["right"] - bd["left"]) // 4
        # "scroll down" = reveal content below = finger moves up
        x1, y1, x2, y2 = {"DOWN": (cx, cy + hh, cx, cy - hh), "UP": (cx, cy - hh, cx, cy + hh),
                          "RIGHT": (cx + hw, cy, cx - hw, cy), "LEFT": (cx - hw, cy, cx + hw, cy)}[res.direction]
        return sh(f"input swipe {x1} {y1} {x2} {y2} 300")[1]
    return 0.0


# --------------------------------------------------------------------------- commands CLI

def cmd_apps(a):
    t = time.time()
    apps = build_apps(only=set(FIXTURE_PKGS + EXTRA_PKGS))
    nolabel = [x["packageName"] for x in apps if not x.get("label")]
    print(f"{len(apps)} apps, {len(nolabel)} without label ({time.time()-t:.0f}s)")
    print("no label:", nolabel)


def cmd_dump(a):
    with DeviceLock():
        snap, ms = capture()
    snap = strip_private(snap)
    p = a.out or os.path.join(RUNS, "last_dump.json")
    os.makedirs(os.path.dirname(p), exist_ok=True)
    json.dump(snap, open(p, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    print(f"{snap['packageName']}/{snap['activityName']} nodes={len(snap['nodes'])} dump={ms:.0f}ms -> {p}")


def cmd_resolve(a):
    apps = load_apps()
    snap, ms = capture()
    t = time.perf_counter()
    r = resolve(a.command, snap, apps)
    print(json.dumps(r.d(), ensure_ascii=False), f"dump={ms:.0f}ms resolve={(time.perf_counter()-t)*1000:.2f}ms")


def cmd_run(a):
    import commands as C
    C.run(sys.modules[__name__], a)


def main():
    ap = argparse.ArgumentParser()
    sp = ap.add_subparsers(dest="cmd", required=True)
    sp.add_parser("apps").set_defaults(f=cmd_apps)
    d = sp.add_parser("dump"); d.add_argument("out", nargs="?"); d.set_defaults(f=cmd_dump)
    r = sp.add_parser("resolve"); r.add_argument("command"); r.set_defaults(f=cmd_resolve)
    u = sp.add_parser("run"); u.add_argument("--ids", default=""); u.set_defaults(f=cmd_run)
    a = ap.parse_args()
    a.f(a)


if __name__ == "__main__":
    sys.path.insert(0, HERE)
    main()
