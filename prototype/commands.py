"""P0 command set + runner. Setup steps are raw adb (not timed, not resolved by tier 0)."""
import json, os, re, time

SET_ = "com.android.settings"
CLOCK = "com.sec.android.app.clockpackage"
CALC = "com.sec.android.app.popupcalculator"
CAM = "com.sec.android.app.camera"

# setup steps: ("home",) ("start", component) ("tapt", text) ("scroll", "DOWN"|"UP") ("url", url) ("sleep", s)
# expect: pkg (foreground package after), act (regex on activity), kind (resolver result kind),
#         changed (screen text set differs), text_any (any of these appear in the after-screen text),
#         selected (node text that must be selected), formula (calc formula endswith)
# tier0: True if rules are expected to solve it; False = must fall through to "needs brain".
COMMANDS = [
    # ---- app launch
    dict(id=1, cmd="設定を開いて", cat="launch", setup=[("home",)], expect=dict(pkg=SET_)),
    dict(id=2, cmd="時計開いて", cat="launch", setup=[("home",)], expect=dict(pkg=CLOCK)),
    dict(id=3, cmd="電卓を起動して", cat="launch", setup=[("home",)], expect=dict(pkg=CALC)),
    dict(id=4, cmd="クロームを開いて", cat="launch", setup=[("home",)], expect=dict(pkg="com.android.chrome")),
    dict(id=5, cmd="プレイストア開いて", cat="launch", setup=[("home",)], expect=dict(pkg="com.android.vending")),
    dict(id=6, cmd="カメラ開いて", cat="launch", setup=[("home",)], expect=dict(pkg=CAM), then_home=True),
    dict(id=7, cmd="せっていを開いて", cat="launch-fold", setup=[("home",)], expect=dict(pkg=SET_)),
    dict(id=8, cmd="設定アプリを開いて", cat="launch-fold", setup=[("home",)], expect=dict(pkg=SET_)),
    dict(id=9, cmd="Ｃｈｒｏｍｅを開いて", cat="launch-fold", setup=[("home",)], expect=dict(pkg="com.android.chrome")),
    dict(id=10, cmd="ユーチューブを開いて", cat="launch-alias", setup=[("home",)], expect=dict(pkg="com.google.android.youtube"), then_home=True),
    dict(id=11, cmd="地図を開いて", cat="launch-alias", setup=[("home",)], expect=dict(pkg="com.google.android.apps.maps"), then_home=True),
    dict(id=12, cmd="ファイルを開いて", cat="launch-alias", setup=[("home",)], expect=dict(pkg="com.sec.android.app.myfiles"), then_home=True),
    # ---- navigation
    dict(id=13, cmd="ホームに戻って", cat="nav", setup=[("home",), ("start", "com.android.settings/.Settings"), ("sleep", 1.5)], expect=dict(home=True)),
    dict(id=14, cmd="戻って", cat="nav", setup=[("home",), ("start", "com.android.settings/.Settings"), ("sleep", 1.5), ("tapt", "ディスプレイ"), ("sleep", 1.2)],
         expect=dict(act_changed=True)),
    dict(id=15, cmd="下にスクロール", cat="scroll", setup=[("home",), ("start", "com.android.settings/.Settings"), ("sleep", 1.5)], expect=dict(pkg=SET_, changed=True)),
    dict(id=16, cmd="上にスクロール", cat="scroll", setup=[("home",), ("start", "com.android.settings/.Settings"), ("sleep", 1.5), ("scroll", "DOWN"), ("sleep", 1.0)], expect=dict(pkg=SET_, changed=True)),
    # ---- tap by visible text
    dict(id=17, cmd="ディスプレイを押して", cat="tap", setup=[("home",), ("start", "com.android.settings/.Settings"), ("sleep", 1.5)],
         expect=dict(pkg=SET_, changed=True, text_any=["明るさ", "ダークモード", "ダーク"])),
    dict(id=18, cmd="「バッテリー」を開いて", cat="tap", setup=[("home",), ("start", "com.android.settings/.Settings"), ("sleep", 1.5)],
         expect=dict(pkg=SET_, changed=True, text_any=["バッテリー"])),
    dict(id=19, cmd="サウンドとバイブをタップ", cat="tap", setup=[("home",), ("start", "com.android.settings/.Settings"), ("sleep", 1.5)],
         expect=dict(pkg=SET_, changed=True, act_changed=True)),
    dict(id=20, cmd="他のオプションを押して", cat="tap", setup=[("home",), ("alarms",), ("sleep", 2.0)],
         expect=dict(pkg=CLOCK, changed=True), then_back=True),
    dict(id=21, cmd="ストップウォッチをタップ", cat="tap-idle-fail", setup=[("home",), ("start", "com.sec.android.app.clockpackage/.ClockPackage"), ("sleep", 2.5)],
         expect=dict(pkg=CLOCK, selected="ストップウォッチ")),
    dict(id=22, cmd="7を押して", cat="tap-calc", setup=[("home",), ("start", "com.sec.android.app.popupcalculator/.Calculator"), ("sleep", 1.5)],
         expect=dict(pkg=CALC, formula="7")),
    dict(id=23, cmd="プラスを押して", cat="tap-calc", setup=[("home",), ("start", "com.sec.android.app.popupcalculator/.Calculator"), ("sleep", 1.5), ("tapt", "7"), ("sleep", 0.5)],
         expect=dict(pkg=CALC, formula="+")),
    dict(id=24, cmd="Learn moreを押して", cat="tap-webview", setup=[("home",), ("url", "https://example.com"), ("sleep", 4.0)],
         expect=dict(pkg="com.android.chrome", changed=True, text_any=["iana", "IANA"])),
    # ---- must fall through to the brain
    dict(id=25, cmd="このページを要約して", cat="brain", setup=[("home",)], expect=dict(brain=True)),
    dict(id=26, cmd="一番上の記事を開いて", cat="brain", setup=[("home",)], expect=dict(brain=True)),
    dict(id=27, cmd="Wi-Fiはオンになってる？", cat="brain", setup=[("home",)], expect=dict(brain=True)),
    dict(id=28, cmd="明日の天気を教えて", cat="brain", setup=[("home",)], expect=dict(brain=True)),
    dict(id=29, cmd="Chromeでexample.comを開いて", cat="brain", setup=[("home",)], expect=dict(brain=True)),
]

LAUNCHER_CACHE = {}


def texts_of(snap):
    s = set()
    for n in snap["nodes"]:
        if n.get("_pkg") == "com.android.systemui":
            continue
        for k in ("text", "contentDescription"):
            if n[k]:
                s.add(n[k])
    return s


def run_setup(P, steps):
    for st in steps:
        k = st[0]
        if k == "home":
            P.sh("input keyevent KEYCODE_HOME"); time.sleep(0.8)
        elif k == "start":
            P.sh(f"am start -f 0x10008000 -n {st[1]}")
        elif k == "sleep":
            time.sleep(st[1])
        elif k == "tapt":
            snap, _ = P.capture()
            n, _why = P.match_screen_a(st[1], snap, True)
            if not n:
                raise RuntimeError(f"setup tapt failed for {st[1]}: {_why}")
            bd = n["bounds"]
            P.sh(f"input tap {(bd['left']+bd['right'])//2} {(bd['top']+bd['bottom'])//2}")
        elif k == "scroll":
            snap, _ = P.capture()
            r = P.Result("scroll", direction=st[1])
            P.execute(r, snap)
        elif k == "alarms":
            P.sh("am start -f 0x10008000 -a android.intent.action.SHOW_ALARMS")
        elif k == "url":
            P.sh(f"am start -a android.intent.action.VIEW -d {st[1]} com.android.chrome 2>/dev/null || am start -a android.intent.action.VIEW -d {st[1]} -p com.android.chrome")


def launcher_pkg(P):
    if "p" not in LAUNCHER_CACHE:
        out, _ = P.sh("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME")
        m = re.search(r"([\w.]+)/", out.strip().splitlines()[-1])
        LAUNCHER_CACHE["p"] = m.group(1) if m else None
    return LAUNCHER_CACHE["p"]


def check(P, c, res, before, after, fg, before_fg=(None, None)):
    e = c["expect"]
    pkg, act = fg
    if e.get("brain"):
        return res.kind == "brain", "expected brain, got " + res.kind
    if res.kind == "brain":
        return False, "unresolved: " + res.why
    probs = []
    if "pkg" in e and pkg != e["pkg"]:
        probs.append(f"foreground {pkg} != {e['pkg']}")
    if e.get("home") and pkg != launcher_pkg(P):
        probs.append(f"not at launcher ({pkg})")
    if e.get("act_changed") and (before is None or (pkg, act) == tuple(before_fg)):
        probs.append("activity unchanged")
    if e.get("changed"):
        if after is None or texts_of(after) == texts_of(before):
            probs.append("screen unchanged")
    if "text_any" in e:
        T = " ".join(texts_of(after)) if after else ""
        if not any(t in T for t in e["text_any"]):
            probs.append("expected text not found")
    if "not_text_any" in e:
        T = " ".join(texts_of(after)) if after else ""
        if any(t in T for t in e["not_text_any"]):
            probs.append("still on sub-page")
    if "selected" in e:
        ok = any(n.get("_selected") and e["selected"] in ((n["text"] or "") + (n["contentDescription"] or ""))
                 for n in (after["nodes"] if after else []))
        if not ok:
            probs.append("tab not selected")
    if "formula" in e:
        f = [n for n in (after["nodes"] if after else []) if (n["resourceId"] or "").endswith(("calc_edt_formula", "calc_tv_formula"))]
        txt = " ".join((n["text"] or "") + (n["contentDescription"] or "") for n in f)
        if e["formula"] not in txt and not (e["formula"] == "+" and "足し算" in txt):
            probs.append(f"formula '{txt}' lacks {e['formula']}")
    return not probs, "; ".join(probs)


def run(P, a):
    apps = P.load_apps()
    ids = set()
    for part in filter(None, a.ids.split(",")):
        lo, _, hi = part.partition("-")
        ids.update(range(int(lo), int(hi or lo) + 1))
    sel = [c for c in COMMANDS if not ids or c["id"] in ids]
    out_path = os.path.join(P.RUNS, "results.jsonl")
    os.makedirs(P.RUNS, exist_ok=True)
    with P.DeviceLock():
        try:
            for c in sel:
                rec = dict(id=c["id"], cmd=c["cmd"], cat=c["cat"], expect=c["expect"])
                try:
                    run_setup(P, c["setup"])
                    try:
                        before, dump_ms = P.capture()
                    except Exception as ex:
                        before, dump_ms = P.empty_snapshot(), None
                        rec["dump_failed"] = str(ex)[:120]
                    t = time.perf_counter()
                    res = P.resolve(c["cmd"], before, apps, use_alias=True)
                    resolve_ms = (time.perf_counter() - t) * 1000
                    base = P.resolve(c["cmd"], before, apps, use_alias=False)
                    rec.update(dump_ms=None if dump_ms is None else round(dump_ms), resolve_ms=round(resolve_ms, 2), result=res.d(), baseline=base.d(),
                               pre_fg=[before["packageName"], before["activityName"]], pre_nodes=len(before["nodes"]))
                    action_ms = None
                    after = None
                    if res.kind != "brain":
                        action_ms = P.execute(res, before)
                        time.sleep(1.6 if res.kind == "launch" else 1.0)
                    fg, _ = P.foreground()
                    if res.kind != "brain":
                        try:
                            after, _ = P.capture()
                        except Exception as ex:
                            rec["after_error"] = str(ex)
                    rec.update(action_ms=None if action_ms is None else round(action_ms), post_fg=list(fg))
                    ok, why = check(P, c, res, before, after, fg, (before['packageName'], before['activityName']))
                    # baseline (no aliases) correctness, launches only: compare resolved package with expectation
                    if base.kind == "launch":
                        rec["baseline_ok"] = base.package == c["expect"].get("pkg")
                    elif c["expect"].get("brain"):
                        rec["baseline_ok"] = base.kind == "brain"
                    else:
                        rec["baseline_ok"] = (base.kind == res.kind) and ok if base.kind != "brain" else False
                    rec.update(tier0=res.kind != "brain", correct=bool(ok), note=why)
                    if c.get("then_back"):
                        P.sh("input keyevent KEYCODE_BACK"); time.sleep(0.5)
                    if c.get("then_home"):
                        P.sh("input keyevent KEYCODE_HOME")
                except Exception as ex:
                    rec.update(tier0=False, correct=False, note="ERROR " + repr(ex))
                with open(out_path, "a", encoding="utf-8") as f:
                    f.write(json.dumps(rec, ensure_ascii=False) + "\n")
                print(c["id"], c["cmd"], "->", rec.get("result", {}).get("kind"), "OK" if rec["correct"] else "NG", rec.get("note", ""),
                      rec.get("dump_ms"), rec.get("action_ms"))
        finally:
            P.sh("input keyevent KEYCODE_HOME")
