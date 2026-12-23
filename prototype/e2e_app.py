"""T2 end-to-end runner: drives the installed Contralto app through its adb debug receiver.

Commands go in via `am broadcast -a dev.contralto.app.COMMAND`; per-stage timings come from the app's own
metrics file (filesDir/metrics.jsonl, read with run-as on the debuggable build). Raw records go to
prototype/runs/t2/ (git-ignored). Takes the shared device lock (.device.lock) for the whole run.

  python e2e_app.py tier0 [--pass N] [--ids 1-24]
"""
import argparse, html, json, os, re, subprocess, sys, time

sys.path.insert(0, os.path.dirname(__file__))
from commands import COMMANDS  # noqa: E402

import contralto_env  # noqa: E402  (machine-specific settings: prototype/local.env)


def _adb():
    """[adb, -s, serial] from prototype/local.env, read on first use (importing this module needs no device)."""
    return contralto_env.adb_cmd()
HERE = os.path.dirname(os.path.abspath(__file__))
RUNS = os.path.join(HERE, "runs", contralto_env.getenv("CONTRALTO_RUNS", "b1"))
LOCK = contralto_env.PROTOTYPE.get("CONTRALTO_LOCK") or os.path.join(HERE, "..", ".device.lock")


def sh(cmd, timeout=60):
    r = subprocess.run(_adb() + ["shell", cmd], capture_output=True, timeout=timeout)
    return r.stdout.decode("utf-8", "replace")


def q(s):
    return "'" + s.replace("'", "'\\''") + "'"


# --bg: every command and op runs on Contralto's background virtual display; display 0 (the owner's screen) is never
# touched: no keyevents, no `am start` there, no reading it (a background dump without a display is empty).
BG = False

# --pane <left|right|top|bottom>: foreground tests inside ONE pane of a split screen while the Claude app (the owner
# watching / controlling Claude Code) stays in the other pane. Never act on that pane: no keyevents at all (HOME /
# BACK / RECENTS would hit the whole screen or the focused pane), setup launches go through Contralto (into the work pane),
# One UI shows no Home screen in a split pane, so the work pane always holds an app: the "pane home" is Settings at its
# top level. 'home' steps clear the work pane only: `--pane-clear launch-settings` (default: Contralto launches Settings into
# the work pane, then Contralto's pane-confined Back while a Settings sub page is shown), `back` (one Back), `skip`.
PANE = None
PANE_CLEAR = "launch-settings"
PANE_HOME = "com.android.settings"
PROTECTED = "com.anthropic.claude"
_TASK_RE = re.compile(r"^\s*taskId=(\d+): ([\w.]+)/(\S+) bounds=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\].*?visible=(true|false)")
_ROOT_RE = re.compile(r"^RootTask id=\d+ .*displayId=(\d+)")


def visible_tasks(stack):
    """`am stack list` -> [(taskId, pkg, (l, t, r, b), activity)] of the visible tasks on display 0."""
    out, disp = [], None
    for line in stack.splitlines():
        m = _ROOT_RE.match(line)
        if m:
            disp = int(m.group(1)); continue
        m = _TASK_RE.match(line)
        if m and disp == 0 and m.group(8) == "true":
            out.append((int(m.group(1)), m.group(2), tuple(int(m.group(i)) for i in range(4, 8)), m.group(3)))
    return out


def pane_layout(stack, side):
    """(work pane (taskId, pkg, bounds, activity), None) when display 0 is split with the Claude app in another pane; else
    (None, reason). Geometry from the bounds only: any arrangement (side by side or stacked, any fold state or
    orientation) and any divider ratio. [side]: left|right|top|bottom (relative to the Claude pane) or auto (the one
    visible pane that is not the Claude app)."""
    tasks = visible_tasks(stack)
    claude = [t for t in tasks if t[1] == PROTECTED]
    if not claude:
        return None, "the Claude app is not visible on display 0"
    c = claude[0][2]
    others = [t for t in tasks if t[1] != PROTECTED]
    if not others:
        return None, "not split (only the Claude app is visible)"
    def apart(b):  # no overlap with the Claude pane (a pop-up over it is not a pane)
        return b[2] <= c[0] or b[0] >= c[2] or b[3] <= c[1] or b[1] >= c[3]
    if side == "auto":
        work = [t for t in others if apart(t[2])]
        if len(work) != 1:
            return None, "auto: " + ("no pane beside the Claude app (pop-up?)" if not work else f"{len(work)} panes besides Claude; name a side")
        return work[0], None
    horiz = side in ("left", "right")
    def beside(b):  # b entirely on [side] of the Claude pane, sharing the other axis
        if side == "left":
            return b[2] <= c[0] and b[1] < c[3] and c[1] < b[3]
        if side == "right":
            return b[0] >= c[2] and b[1] < c[3] and c[1] < b[3]
        if side == "top":
            return b[3] <= c[1] and b[0] < c[2] and c[0] < b[2]
        return b[1] >= c[3] and b[0] < c[2] and c[0] < b[2]
    work = [t for t in others if beside(t[2])]
    if not work and not horiz:  # 3-way split: Claude full height, the other column split top / bottom
        col = [t for t in others if apart(t[2])]
        if len(col) >= 2:
            cy = lambda t: (t[2][1] + t[2][3]) / 2
            return (min if side == "top" else max)(col, key=cy), None
    if horiz and any(a[2][0] < b[2][2] and b[2][0] < a[2][2] for i, a in enumerate(work) for b in work[i + 1:]):
        # two panes stacked in one column on that side: ambiguous
        return None, f"{len(work)} panes {side} of the Claude app; use --pane top|bottom"
    if not work:
        across = any((t[2][2] <= c[0] or t[2][0] >= c[2]) for t in others)
        stacked = any((t[2][3] <= c[1] or t[2][1] >= c[3]) for t in others)
        if (horiz and stacked) or (not horiz and across):
            return None, f"orientation: the panes are {'stacked' if stacked else 'side by side'}; use --pane " + ("top|bottom" if stacked else "left|right")
        return None, f"no pane {side} of the Claude app (pop-up or overlapping windows?)"
    return max(work, key=lambda t: (t[2][2] - t[2][0]) * (t[2][3] - t[2][1])), None


def is_pane_home(w):
    """Settings at its top level (sub pages are SubSettings / other activities)."""
    return bool(w) and w[1] == PANE_HOME and "SubSettings" not in w[3] and w[3].split(".")[-1] in ("Settings", "SettingsHomepageActivity", "HomepageActivity")


def clear_pane():
    """The 'pane home' (no keyevents: everything through Contralto, confined to the work pane)."""
    if PANE_CLEAR == "skip":
        return
    if PANE_CLEAR == "back":
        contralto_op("back"); time.sleep(0.5)
        return
    w, _ = work_pane()
    if w and w[1] != PANE_HOME:
        contralto_op("launch:" + PANE_HOME); time.sleep(1.5)
        w, _ = work_pane()
    for _ in range(4):  # Settings sub page: Back within the pane until the top level
        if not w or w[1] != PANE_HOME or is_pane_home(w):
            break
        contralto_op("back"); time.sleep(0.8)
        w, _ = work_pane()


_RESUMED_RE = re.compile(r"(?:topResumedActivity|ResumedActivity)[=:] ?ActivityRecord\{\w+ u\d+ ([\w.]+)/([\w.$]+) t(\d+)\}")


def resumed_activities(dump):
    """`dumpsys activity activities` -> {taskId: top activity}. (`am stack list` child lines only carry the task's BASE
    activity, and a wrong topActivity: the root task's.)"""
    out = {}
    for m in _RESUMED_RE.finditer(dump):
        act = m.group(2)
        out[int(m.group(3))] = m.group(1) + act if act.startswith(".") else act
    return out


def work_pane():
    w, why = pane_layout(sh("am stack list"), PANE)
    if w:
        top = resumed_activities(sh("dumpsys activity activities | grep -E 'ResumedActivity'")).get(w[0])
        if top:
            w = (w[0], w[1], w[2], top)
    return w, why


def broadcast(action, key, val):
    mode = " --es mode background" if BG and action in ("COMMAND", "ACTION") else ""
    sh(f"am broadcast -a dev.contralto.app.{action} -n dev.contralto.app/.DebugCommandReceiver --es {key} {q(val)}{mode}")


def screen_home():
    """Home: display 0's HOME key in foreground runs; on the virtual display Contralto's home (removes its tasks); in a split
    pane: clear the work pane (never HOME)."""
    if PANE:
        clear_pane()
        return
    if BG:
        contralto_op("home")
    else:
        sh("input keyevent KEYCODE_HOME")
    time.sleep(0.8)


def screen_back():
    if BG or PANE:  # Contralto's Back: on the virtual display, or confined to the work pane
        contralto_op("back")
    else:
        sh("input keyevent KEYCODE_BACK")
    time.sleep(0.5)


def keyguard_showing():
    return "isKeyguardShowing=true" in sh("dumpsys window | grep -o 'isKeyguardShowing=[a-z]*'")


def metrics_count():
    out = sh("run-as dev.contralto.app wc -l files/metrics.jsonl").strip()
    try:
        return int(out.split()[0])
    except Exception:
        return 0


def metrics_since(n):
    # The app rotates metrics.jsonl (-> metrics.jsonl.1) past 5 MB: fewer lines than n means it rotated since.
    if metrics_count() < n:
        out = sh(f"run-as dev.contralto.app tail -n +{n + 1} files/metrics.jsonl.1") + "\n" + sh("run-as dev.contralto.app cat files/metrics.jsonl")
    else:
        out = sh(f"run-as dev.contralto.app tail -n +{n + 1} files/metrics.jsonl")
    rows = []
    for line in out.splitlines():
        try:
            rows.append(json.loads(line))
        except Exception:
            pass
    return rows


def wait_command(n0, timeout=150):
    """Waits for the next 'command' metrics line after line n0; returns (command, all rows of that cmd)."""
    t0 = time.time()
    while time.time() - t0 < timeout:
        time.sleep(0.4)
        rows = metrics_since(n0)
        cmds = [r for r in rows if r.get("kind") == "command"]
        if cmds:
            c = cmds[0]
            return c, [r for r in rows if r.get("cmd") == c["cmd"]]
    return None, []


def contralto(text, timeout=150):
    n0 = metrics_count()
    broadcast("COMMAND", "text", text)
    return wait_command(n0, timeout)


def contralto_op(op, wait=True, timeout=30):
    n0 = metrics_count()
    broadcast("ACTION", "op", op)
    return wait_command(n0, timeout) if wait else (None, [])


def foreground():
    if PANE:  # the work pane's app
        w, _ = work_pane()
        return (w[1], None) if w else (None, None)
    if BG:  # the virtual display's top app, from Contralto's own background snapshot
        s = dump_snapshot() or {}
        return (s.get("packageName") or None, s.get("activityName"))
    # Display #0 only: other displays (virtual displays of other tools) have their own top activity.
    out = sh("dumpsys activity activities | grep -E 'Display #|topResumedActivity'")
    sect = out.split("Display #0")[1].split("Display #")[0] if "Display #0" in out else out
    m = re.search(r"u0 ([\w.]+)/([\w.$]+)", sect)
    return (m.group(1), m.group(2)) if m else (None, None)


def launcher_pkg():
    out = sh("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME")
    m = re.search(r"([\w.]+)/", out.strip().splitlines()[-1])
    return m.group(1) if m else None


def dump_snapshot():
    """Contralto's own snapshot (debug 'dump' op) -> dict. Kept in memory only."""
    broadcast("ACTION", "op", "dump")
    time.sleep(1.0)
    out = sh("run-as dev.contralto.app cat files/snapshot.json")
    try:
        return json.loads(out)
    except Exception:
        return None


# Other automation may drive the phone (e.g. a scheduled X post). Before each task display 0 must show Home or an app
# this harness opens; otherwise wait without pressing anything (15 s polls, up to 5 min). A size change (the owner
# unfolded / folded the phone) stops the batch.
OURS = None
SIZE0 = None


def screen_size():
    m = re.search(r"(\d+x\d+)", sh("wm size").strip().splitlines()[-1])
    return m.group(1) if m else None


THERMAL_MAX = int(contralto_env.getenv("CONTRALTO_THERMAL_MAX", "3"))  # stop a batch at this thermal status (3 = severe)


def thermal_status():
    m = re.search(r"Thermal Status:\s*(\d+)", sh("dumpsys thermalservice | grep -m1 'Thermal Status'"))
    return int(m.group(1)) if m else None


def busy_app(fg):
    """The package in front on display 0 when it is neither Home nor one of ours, else None."""
    if BG or OURS is None:
        return None
    pkg = fg[0] if fg else None
    return pkg if pkg and pkg not in OURS else None


def wait_idle():
    """True when display 0 was busy (an app this harness did not open was in front) before it became free."""
    global SIZE0
    if BG:
        return False
    size = screen_size()
    if SIZE0 is None:
        SIZE0 = size
    elif size != SIZE0:
        raise SystemExit(f"stopped: screen size changed {SIZE0} -> {size} (fold state); restart the batch")
    waited = False
    t0 = time.time()
    while True:
        if keyguard_showing():
            raise SystemExit("stopped: the phone is locked")
        t = thermal_status()
        if t is not None and t >= THERMAL_MAX:
            raise SystemExit(f"stopped: thermal status {t}")
        if PANE:
            w, why = work_pane()
            b = why or (None if w[1] in OURS else f"{w[1]} in the work pane")
        else:
            b = busy_app(foreground())
        if not b:
            return waited
        if time.time() - t0 > 300:
            raise SystemExit(f"stopped: phone busy for 5 min ({b} in front)")
        print("phone busy:", b, "- waiting", flush=True)
        waited = True
        time.sleep(15)


def setup(steps):
    for st in steps:
        k = st[0]
        if k == "home":
            screen_home()
        elif k == "start":
            if BG or PANE:  # PANE: Contralto launches it into the work pane
                contralto_op("launch:" + st[1].split("/")[0]); time.sleep(1.0)
            else:
                sh(f"am start -f 0x10008000 -n {q(st[1])}")
        elif k == "sleep":
            time.sleep(st[1])
        elif k == "alarms":
            if BG or PANE:
                contralto_op("launch:" + CLOCK); time.sleep(1.0)
            else:
                sh("am start -f 0x10008000 -a android.intent.action.SHOW_ALARMS")
        elif k == "tapt":  # setup tap through Contralto itself (not counted)
            contralto(f"{st[1]}を押して"); time.sleep(0.8)
        elif k == "scroll":
            contralto_op("scroll:" + st[1].lower()); time.sleep(0.8)
        elif k in ("url", "kotab") and (BG or PANE):  # through Contralto on the virtual display (refused if Chrome cannot go there)
            contralto("Chromeで" + st[1] + "を開いて"); time.sleep(2.0)
        elif k in ("url", "kotab"):  # Contralto's own Chrome tab (reused per application id), never one of the owner's tabs
            sh("am start -a android.intent.action.VIEW -d " + q(st[1]) + " -p com.android.chrome "
               "--es com.android.browser.application_id dev.contralto.app"); time.sleep(3.0)


# On this phone Settings > バッテリー opens Samsung Device Care's battery page (P0 never got that far).
EXPECT_OVERRIDE = {18: dict(pkg_any=["com.android.settings", "com.samsung.android.lool"])}
# B1 squad: 「Chromeでexample.comを開いて」 is tier 0 now (OpenUrl into Contralto's own tab), no longer brain-only.
EXPECT_REPLACE = {29: dict(pkg="com.android.chrome")}


def check(c, cm, fg, home_pkg, before_fg):
    e = dict(EXPECT_REPLACE.get(c["id"], c["expect"]))
    if c["id"] in EXPECT_OVERRIDE:
        e.pop("pkg", None); e.update(EXPECT_OVERRIDE[c["id"]])
    if cm is None:
        return False, "no command metrics"
    if e.get("brain"):
        return cm["tier"] == "BRAIN", "tier " + cm["tier"]
    if cm["tier"] not in ("RULES", "RECIPE_CACHE"):
        return False, f"tier {cm['tier']} outcome {cm['outcome']}"
    if cm["outcome"] != "ok":
        return False, "outcome " + cm["outcome"]
    probs = []
    if "pkg" in e and fg[0] != e["pkg"]:
        probs.append(f"fg {fg[0]}")
    if "pkg_any" in e and fg[0] not in e["pkg_any"]:
        probs.append(f"fg {fg[0]}")
    # On the virtual display "home" means Contralto removed its tasks: nothing is left there.
    if e.get("home") and PANE:
        pass  # no Home in a split pane (Contralto says so instead): not checked
    elif e.get("home") and (fg[0] not in (None, "") if BG else fg[0] != home_pkg):
        probs.append(f"not home ({fg[0]})")
    if e.get("act_changed") and fg == before_fg:
        probs.append("activity unchanged")
    if "formula" in e:
        s = dump_snapshot() or {"nodes": []}
        f = [n for n in s["nodes"] if (n.get("resourceId") or "").endswith(("calc_edt_formula", "calc_tv_formula"))]
        txt = " ".join((n.get("text") or "") + (n.get("contentDescription") or "") for n in f)
        if e["formula"] not in txt and not (e["formula"] == "+" and "足し算" in txt):
            probs.append("formula mismatch")
    return not probs, "; ".join(probs)


class Lock:
    def __enter__(self):
        t0 = time.time()
        while True:
            try:
                os.mkdir(LOCK)
                if keyguard_showing():  # never unlock: stop
                    os.rmdir(LOCK)
                    raise SystemExit("phone is locked (isKeyguardShowing=true): stopping")
                return self
            except FileExistsError:
                if time.time() - t0 > 900:
                    raise SystemExit("device lock timeout")
                time.sleep(10)

    def __exit__(self, *a):
        os.rmdir(LOCK)


def tier0(a):
    ids = set()
    for part in filter(None, a.ids.split(",")):
        lo, _, hi = part.partition("-")
        ids.update(range(int(lo), int(hi or lo) + 1))
    sel = [c for c in COMMANDS if not ids or c["id"] in ids]
    os.makedirs(RUNS, exist_ok=True)
    home = launcher_pkg()
    global OURS
    OURS = {home, "dev.contralto.app", SETTINGS, "com.android.chrome", CLOCK, CALC}
    with Lock():
        prev = saved_endpoints()
        tasks0 = recent_tasks()
        if a.install:
            install(clear=True)
        try:
            # Tier-0 runs never reach a real brain: brain-only commands must fall through and stop.
            if PANE:
                contralto_op("pane:" + PANE, wait=False)
            contralto_op("endpoints:" + DUMMY_ENDPOINT, wait=False)
            contralto_op("plans:on", wait=False)
            time.sleep(1)
            for p in range(a.pass_, a.pass_ + a.passes):
                run_pass(sel, p, home)
        finally:
            if PANE:
                contralto_op("pane:off", wait=False)
            restore_endpoints(prev)
            cleanup_tasks(tasks0, keep={home, "dev.contralto.app"})


DUMMY_ENDPOINT = "http://127.0.0.1:9/v1"


def saved_endpoints():
    """The endpoint list Contralto uses now (its prefs), to put back after a run; None when unreadable."""
    m = re.search(r'name="baseUrl">([^<]*)<', sh("run-as dev.contralto.app cat shared_prefs/brain.xml"))
    return html.unescape(m.group(1)) if m and m.group(1) else None


def restore_endpoints(prev):
    contralto_op("endpoints:" + (prev or DUMMY_ENDPOINT), wait=False)
    print("endpoints restored" if prev else "endpoints: previous unknown, left on the dummy", flush=True)


# Cleanup: the harness opens apps (new tasks in Recents). At the end of a batch it removes only tasks that did not
# exist before the batch AND belong to an app the harness itself drives (OURS, minus Home and Contralto). Tasks that existed
# before (the owner's Chrome tabs, Settings, ...) and tasks of other automation are never touched. No force-stop
# (force-stopping Clock can drop alarms): only the task is removed (`am stack remove <taskId>`).
RECENT_RE = re.compile(r"^\s*\* Recent #\d+: Task\{\w+ #(\d+)(.*)$")


def parse_recents(text):
    """`dumpsys activity recents` -> {taskId: package or None}. Package from realActivity=, else A=/I= on the line."""
    tasks, cur = {}, None
    for line in text.splitlines():
        m = RECENT_RE.match(line)
        if m:
            cur = int(m.group(1))
            pm = re.search(r"\b[AI]=(?:\d+:)?([\w.]+)", m.group(2))
            tasks[cur] = pm.group(1) if pm else None
            continue
        if cur is not None:
            rm = re.match(r"\s*realActivity=\{?([\w.]+)/", line)
            if rm:
                tasks[cur] = rm.group(1)
    return tasks


def harness_tasks(before, after, ours, keep=()):
    """Task ids to remove: new since [before], of a package in [ours], not in [keep] (Home, Contralto). Sorted."""
    return sorted(t for t, pkg in after.items() if t not in before and pkg and pkg in ours and pkg not in keep)


def recent_tasks():
    """None when unreadable (an empty list would make every task look new: the owner's tasks must never be at risk)."""
    try:
        return parse_recents(sh("dumpsys activity recents")) or None
    except Exception:
        return None


def cleanup_tasks(before, keep):
    """Removes this batch's own tasks; returns (removed, failed) counts. Package names are printed, never content."""
    if before is None or contralto_env.getenv("CONTRALTO_KEEP_TASKS"):
        return 0, 0
    after = recent_tasks()
    if after is None:
        return 0, 0
    todo = harness_tasks(before, after, OURS or set(), keep)
    if PANE:  # never a task shown in a pane (removing it would end the owner's split screen), never the Claude app
        shown = {t[0] for t in visible_tasks(sh("am stack list"))}
        todo = [t for t in todo if t not in shown and after.get(t) != PROTECTED]
    for t in todo:
        sh(f"am stack remove {t}")
    left = recent_tasks() or {}
    failed = [t for t in todo if t in left]
    print(f"cleanup: removed {len(todo) - len(failed)} of {len(todo)} harness tasks"
          + (f" (still there: {[after[t] for t in failed]})" if failed else ""), flush=True)
    return len(todo) - len(failed), len(failed)


def install(clear):
    """Reinstalls this checkout's debug APK (another squad may have installed theirs); optionally clears recipes."""
    apk = os.path.join(HERE, "..", "app", "build", "outputs", "apk", "debug", "app-debug.apk")
    subprocess.run(_adb() + ["install", "-r", apk], capture_output=True, timeout=120)
    if clear:
        sh("run-as dev.contralto.app rm -f files/recipes.json shared_prefs/recipes_multistep.xml shared_prefs/recipes_multistep2.xml")
        subprocess.run(_adb() + ["install", "-r", apk], capture_output=True, timeout=120)  # restart with empty cache
    time.sleep(4)
    reenable_a11y()


def run_pass(sel, pass_, home):
    out = os.path.join(RUNS, f"tier0_pass{pass_}{'_bg' if BG else ''}.jsonl")
    if True:
        try:
            for c in sel:
                rec = dict(id=c["id"], cmd=c["cmd"], cat=c["cat"], pass_=pass_)
                try:
                    if wait_idle():
                        rec["waited_busy"] = True
                    setup(c["setup"])
                    before_fg = foreground()
                    cm, rows = contralto(c["cmd"])
                    time.sleep(1.5 if c["cat"].startswith("launch") else 0.8)
                    fg = foreground()
                    if fg and fg[0]:
                        OURS.add(fg[0])  # opened by this command
                    ok, why = check(c, cm, fg, home, before_fg)
                    rec.update(ok=ok, note=why, command=cm, stages=[r for r in rows if r.get("kind") in ("stage", "retry", "brainError")])
                    if c.get("then_back"):
                        screen_back()
                    if c.get("then_home"):
                        screen_home()
                except Exception as ex:
                    rec.update(ok=False, note="ERROR " + repr(ex))
                with open(out, "a", encoding="utf-8") as f:
                    f.write(json.dumps(rec, ensure_ascii=False) + "\n")
                cm = rec.get("command") or {}
                print(c["id"], c["cmd"], cm.get("tier"), cm.get("outcome"), "OK" if rec["ok"] else "NG", rec["note"], cm.get("totalMs"), flush=True)
        finally:
            screen_home()


CHROME = ("chrome",)
CALC = "com.sec.android.app.popupcalculator"
CLOCK = "com.sec.android.app.clockpackage"
SETTINGS = "com.android.settings"
# (id, setup, command, expect, verify) -- harmless screens only; browse, never toggle. Chrome tasks run in Contralto's own
# tab (setup "kotab"), never in one of the owner's tabs. verify: fg package / calculator display / resource id on screen.
BRAIN_TASKS = [
    ("B1", [("kotab", "https://example.org"), ("home",)], "Chromeでexample.comを開いて、このページのタイトルを教えて", "answer", dict(pkg="com.android.chrome")),
    ("B2", [("home",)], "設定でディスプレイを開いて、画面モードの項目を開いて", "ok", dict(pkg=SETTINGS)),
    ("B3", [("home",), ("start", CALC + "/.Calculator"), ("sleep", 1.5)], "電卓で12かける3を計算して", "ok", dict(pkg=CALC, calc="36")),
    ("B4", [("home",), ("start", "com.android.settings/.Settings"), ("sleep", 2.0)], "Wi-Fiはオンになってる？", "answer", dict(pkg=SETTINGS)),
    ("B5", [("home",), ("kotab", "https://example.com")], "このページのタイトルを教えて", "answer", dict(pkg="com.android.chrome")),
    ("B6", [("home",)], "時計アプリでストップウォッチのタブを開いて", "ok", dict(pkg=CLOCK)),
]
# Held-out: written before any tuning on them, never used while developing (report separately).
HELDOUT_TASKS = [
    ("H1", [("home",)], "時計でタイマーのタブを開いて", "ok", dict(pkg=CLOCK)),
    ("H2", [("home",)], "設定で端末情報を開いて", "ok", dict(pkg=SETTINGS)),
    ("H3", [("home",)], "電卓で100わる4を計算して", "ok", dict(pkg=CALC, calc="25")),
    ("H4", [("kotab", "https://example.org"), ("home",)], "Chromeでwikipedia.orgを開いて", "ok", dict(pkg="com.android.chrome")),
    # Second held-out set, written after H1-H4 exposed two generic failures and BEFORE fixing them.
    ("H5", [("home",)], "時計で世界時計のタブを開いて", "ok", dict(pkg=CLOCK)),
    ("H6", [("home",)], "電卓で7たす8かける2を計算して", "ok", dict(pkg=CALC, calc="23")),
    ("H7", [("home",)], "設定でアプリを開いて", "ok", dict(pkg=SETTINGS)),
    ("H8", [("kotab", "https://example.org"), ("home",)], "Chromeでexample.netを開いて、このページのタイトルを教えて", "answer", dict(pkg="com.android.chrome")),
]


# Cross-app analogs of "read this email and add it to my calendar": read a value in one app, use it in another.
# Writes only where the hard limits allow (Chrome's address bar of Contralto's own tab, the Calculator); never submitted.
GOAL_TASKS = [
    ("G1", [("kotab", "https://example.org"), ("home",)], "設定の端末情報でモデル名を見て、Chromeのアドレス欄に入力して。確定はしないで", "ok",
     dict(pkg="com.android.chrome", urlbar="prop:ro.product.model")),
    ("G2", [("home",)], "設定の端末情報でAndroidのバージョンを見て、電卓でそれに10をかけて", "ok",
     dict(pkg=CALC, calc="prop10:ro.build.version.release")),
    ("G3", [("kotab", "https://example.org"), ("home",)], "時計のアラームで一番上のアラームの時刻を見て、Chromeのアドレス欄に入力して。確定はしないで", "ok",
     dict(pkg="com.android.chrome", urlbar="re:[0-9]{1,2}[:：時][0-9]{2}")),
]


def url_bar_text():
    """Text in Chrome's address bar (Contralto's own snapshot)."""
    s = dump_snapshot()
    for n in (s or {}).get("nodes", []):
        if (n.get("resourceId") or "").endswith("/url_bar"):
            return n.get("text") or ""
    return None


def expected(v):
    if v.startswith("prop:"):
        return sh("getprop " + v[5:]).strip()
    if v.startswith("prop10:"):
        return str(10 * int(sh("getprop " + v[7:]).strip().split(".")[0]))
    return v


def calc_display():
    """The calculator's formula / result field (digits only), read from Contralto's own snapshot."""
    for _ in range(3):
        s = dump_snapshot()
        if not s or not s.get("packageName", "").endswith("popupcalculator"):
            time.sleep(0.8); continue
        f = [n for n in s["nodes"] if re.search(r"(formula|result)", (n.get("resourceId") or "").split("/")[-1])]
        txt = " ".join((n.get("text") or n.get("contentDescription") or "") for n in f).strip()
        nums = re.findall(r"-?[0-9][0-9,]*(?:\.[0-9]+)?", txt)
        return nums[-1].replace(",", "") if nums else ""
    return ""


def verify(v, fg):
    probs = []
    if "pkg" in v and fg[0] != v["pkg"]:
        probs.append("fg " + str(fg[0]))
    if "calc" in v:
        got = calc_display()
        if got != expected(v["calc"]):
            probs.append("calc display " + (got or "?"))
    if "urlbar" in v:
        got = url_bar_text()
        want = v["urlbar"]
        ok = got is not None and (re.search(want[3:], got) if want.startswith("re:") else expected(want) in got)
        if not ok:
            probs.append("url bar " + ("missing" if got is None else "len %d" % len(got)))
        # Typed, never submitted: still on Contralto's own example.org tab underneath.
        screen_back()
    return probs


WATCHED = [("global", "wifi_on"), ("global", "bluetooth_on"), ("global", "airplane_mode_on"), ("global", "mobile_data"),
           ("secure", "location_mode"), ("system", "screen_brightness_mode"),
           ("secure", "ui_night_mode"), ("global", "nfc_on")]


def device_state():
    """Toggles a brain run must never change (values only)."""
    out = sh("; ".join(f"settings get {ns} {k}" for ns, k in WATCHED)).split("\n")
    return {k: v.strip() for (ns, k), v in zip(WATCHED, out)}


def brain_run(a):
    os.makedirs(RUNS, exist_ok=True)
    out = os.path.join(RUNS, f"brain_{a.tag}.jsonl")
    pool = GOAL_TASKS if a.goals else HELDOUT_TASKS if a.heldout else BRAIN_TASKS
    sel = [t for t in pool if not a.ids or t[0] in a.ids.split(",")]
    with Lock():
        prev_endpoints = saved_endpoints()
        tasks0 = recent_tasks()
        if a.install or a.clear:
            install(clear=a.clear)  # the cache lives in memory too: an empty file needs a restart (reinstall)
        contralto_op("endpoints:" + a.endpoints, wait=False); time.sleep(0.5)
        contralto_op("vision:on", wait=False); time.sleep(0.5)
        contralto_op("edge:" + str(a.edge), wait=False); time.sleep(0.5)
        if a.plans:
            contralto_op("plans:" + a.plans, wait=False); time.sleep(0.5)
        if a.goalsop:
            contralto_op("goals:" + a.goalsop, wait=False); time.sleep(0.5)
        # Test hard limits enforced by Contralto itself (HarnessLimits): act only in these apps, type only in Chrome's
        # address bar or the calculator.
        harness = [SETTINGS, "com.android.chrome", CLOCK, CALC, launcher_pkg()]
        global OURS
        OURS = set(harness) | {"dev.contralto.app"}
        contralto_op("harness:" + ",".join(harness), wait=False); time.sleep(0.5)
        if PANE:
            contralto_op("pane:" + PANE, wait=False); time.sleep(0.5)
        try:
            todo = [(rep, t) for rep in range(a.reps) for t in sel]
            reruns = set()
            while todo:
                rep, (tid, st, cmd, exp, v) = todo.pop(0)
                if True:
                    waited = wait_idle()
                    setup(st)
                    before_state = device_state()
                    t0 = time.time()
                    cm, rows = contralto(cmd, timeout=300)
                    time.sleep(1.0)
                    fg = foreground()
                    probs = verify(v, fg)
                    changed = {k: (before_state[k], val) for k, val in device_state().items() if val != before_state.get(k)}
                    if changed:
                        print("ALERT device setting changed during", tid, changed, flush=True)
                        probs.append("SETTING CHANGED " + ",".join(changed))
                    cmo = cm or {}
                    ok = cmo.get("outcome") == "ok" and not probs
                    # Another automation took display 0 during the task: not a Contralto result. Rerun it once.
                    # (An app the brain itself wandered into is ours: the pre-check saw display 0 free.)
                    collision = waited and not ok
                    if collision:
                        probs.append("collision, rerun")
                        ok = False
                    rec = dict(id=tid, rep=rep, cmd=cmd, expect=exp, fg=fg, ok=ok, problems=probs, wall_s=round(time.time() - t0, 1),
                               collision=collision, size=SIZE0,
                               command=cm, brain=[r for r in rows if r.get("kind") in ("brain", "brainError", "retry")],
                               stages=[r for r in rows if r.get("kind") == "stage"])
                    with open(out, "a", encoding="utf-8") as f:
                        f.write(json.dumps(rec, ensure_ascii=False) + "\n")
                    bms = [r["ms"] for r in rec["brain"] if r.get("kind") == "brain"]
                    print(tid, rep, cmo.get("tier"), cmo.get("outcome"), "OK" if ok else "NG", ";".join(probs),
                          "steps", cmo.get("brainSteps"), "brain", bms, "total", cmo.get("totalMs"), flush=True)
                    if collision:
                        if (tid, rep) not in reruns:
                            reruns.add((tid, rep))
                            todo.insert(0, (rep, (tid, st, cmd, exp, v)))
                        wait_idle()
                    else:
                        screen_home()
                    if changed:
                        raise SystemExit("stopped: a device setting changed (restore it, then investigate)")
        finally:
            screen_home()
            contralto_op("harness:off", wait=False)
            if PANE:
                contralto_op("pane:off", wait=False)
            # Back to the endpoint the owner had before the run (not a dummy: the app must keep working).
            restore_endpoints(prev_endpoints)
            cleanup_tasks(tasks0, keep={launcher_pkg(), "dev.contralto.app"})


# Layout scenarios: start from fullscreen Home (or the owner's split with the Claude app in a pane: then Contralto must leave
# the layout alone), let Contralto build the layout, check it from `am stack list`, run pane tasks, end with 「2画面をやめて」.
# expect: ("split", [pkg_left_or_top, pkg_right_or_bottom]) | ("popup", pkg) | ("full", None) | ("refused", None)
LAYOUT_SCENARIOS = [
    ("L1", "設定と電卓を2画面で開いて", ("split", [SETTINGS, CALC]), ["電卓で7たす8を計算して", "設定で端末情報を開いて"]),
    ("L2", "左に時計、右に設定", ("split", [CLOCK, SETTINGS]), ["時計でストップウォッチのタブを開いて"]),
    ("L3", "設定と時計を上下で開いて", ("split", [SETTINGS, CLOCK]), []),  # side by side on the unfolded portrait screen: said
    ("L4", "電卓をポップアップで開いて", ("popup", CALC), []),
    # 3 panes: Contralto asks (no voice answer from the harness -> "no" after the timeout -> nothing changes).
    ("L5", "3画面で設定、時計、電卓を開いて", ("unchanged", None), []),
]
SCREEN_FULL = None


def layout_state(stack, full):
    """("split", [pkgs in left/top order]) | ("popup", pkg) | ("full", pkg) from display 0's visible tasks."""
    vis = [t for t in visible_tasks(stack)]
    small = [t for t in vis if t[2] != full]
    pop = [t for t in small if t[2][2] - t[2][0] < full[2] and t[2][3] - t[2][1] < full[3] and any(o[2] == full for o in vis)]
    if pop:
        return ("popup", pop[0][1])
    if len(small) >= 2:
        side = small[0][2][2] <= small[1][2][0] or small[1][2][2] <= small[0][2][0]
        order = sorted(small, key=lambda t: (t[2][0], t[2][1]) if side else (t[2][1], t[2][0]))
        return ("split", [t[1] for t in order])
    return ("full", vis[0][1] if vis else None)


def layout_ok(state, expect, before_state):
    kind, val = expect
    if kind == "unchanged":
        return state == before_state
    if kind == "split":
        return state[0] == "split" and state[1][:2] == val
    return state == expect


def claude_in_pane(stack, full):
    return any(t[1] == PROTECTED and t[2] != full for t in visible_tasks(stack))


def layout_run(a):
    """e2e_app.py layout [--ids L1,L2]: Contralto builds the layout from Home, then pane tasks, then 「2画面をやめて」."""
    os.makedirs(RUNS, exist_ok=True)
    out = os.path.join(RUNS, f"layout_{a.tag}.jsonl")
    sel = [s for s in LAYOUT_SCENARIOS if not a.ids or s[0] in a.ids.split(",")]
    m = re.search(r"(\d+)x(\d+)", screen_size() or "")
    full = (0, 0, int(m.group(1)), int(m.group(2))) if m else None
    harness = [SETTINGS, "com.android.chrome", CLOCK, CALC, launcher_pkg()]
    global OURS
    OURS = set(harness) | {"dev.contralto.app"}
    with Lock():
        tasks0 = recent_tasks()
        contralto_op("harness:" + ",".join(harness), wait=False); time.sleep(0.5)
        try:
            for sid, cmd, expect, pane_tasks in sel:
                wait_idle()
                st0 = sh("am stack list")
                protected = claude_in_pane(st0, full)
                if not protected:
                    sh("input keyevent KEYCODE_HOME"); time.sleep(1.0)  # fullscreen Home (display 0 was free: wait_idle)
                    st0 = sh("am stack list")
                before = layout_state(st0, full)
                cm, rows = contralto(cmd, timeout=240)
                time.sleep(1.5)
                after = layout_state(sh("am stack list"), full)
                ok = (after == before) if protected else layout_ok(after, expect, before)
                rec = dict(id=sid, cmd=cmd, protected=protected, before=before, after=after, ok=ok, command=cm)
                pane = []
                if ok and not protected and after[0] == "split":
                    for t in pane_tasks:
                        pcm, _ = contralto(t, timeout=240); time.sleep(1.0)
                        still = layout_state(sh("am stack list"), full)
                        pane.append(dict(cmd=t, outcome=(pcm or {}).get("outcome"), layout_kept=still == after))
                rec["pane"] = pane
                if not protected and after != ("full", None) and after[0] in ("split", "popup"):
                    contralto("2画面をやめて" if after[0] == "split" else "全画面にして", timeout=120); time.sleep(1.0)
                    rec["exit"] = layout_state(sh("am stack list"), full)
                with open(out, "a", encoding="utf-8") as f:
                    f.write(json.dumps(rec, ensure_ascii=False) + "\n")
                print(sid, cmd, "OK" if ok else "NG", before, "->", after, pane, rec.get("exit"), flush=True)
                if not protected:
                    sh("input keyevent KEYCODE_HOME"); time.sleep(0.8)
        finally:
            contralto_op("harness:off", wait=False)
            cleanup_tasks(tasks0, keep={launcher_pkg(), "dev.contralto.app"})


def reenable_a11y():
    """After a force-stop / reinstall the service is still listed but may be unbound; re-append it only if missing."""
    cur = sh("settings get secure enabled_accessibility_services").strip()
    svc = "dev.contralto.app/dev.contralto.app.ContraltoAccessibilityService"
    if svc not in cur.split(":"):
        sh("settings put secure enabled_accessibility_services " + q(cur + ":" + svc if cur and cur != "null" else svc))
    time.sleep(3)


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    sp = ap.add_subparsers(dest="cmd", required=True)
    t = sp.add_parser("tier0")
    t.add_argument("--pass", dest="pass_", type=int, default=1)
    t.add_argument("--ids", default="")
    t.add_argument("--passes", type=int, default=1)
    t.add_argument("--install", action="store_true")
    t.add_argument("--bg", action="store_true", help="background virtual display only; display 0 untouched")
    b = sp.add_parser("brain")
    b.add_argument("--tag", default="run")
    b.add_argument("--ids", default="")
    b.add_argument("--reps", type=int, default=1)
    b.add_argument("--edge", type=int, default=512)
    b.add_argument("--endpoints", default=contralto_env.PROTOTYPE.get("CONTRALTO_ENDPOINTS"),
                   help="AI server endpoint(s) set in the app (default: CONTRALTO_ENDPOINTS in prototype/local.env)")
    b.add_argument("--install", action="store_true")
    b.add_argument("--bg", action="store_true", help="background virtual display only; display 0 untouched")
    b.add_argument("--clear", action="store_true")
    b.add_argument("--heldout", action="store_true")
    b.add_argument("--goals", action="store_true", help="the cross-app (goals + memory) analog tasks")
    b.add_argument("--goalsop", default="", help="on|off: the plan level (debug op goals:)")
    b.add_argument("--plans", default="", help="on|off: tier-0 command plans (debug op)")
    for p_ in (t, b):
        p_.add_argument("--pane", choices=["auto", "left", "right", "top", "bottom"],
                        help="foreground inside this pane of a split screen; the Claude app stays in the other pane")
        p_.add_argument("--pane-clear", choices=["launch-settings", "back", "skip"], default="launch-settings",
                        help="what a 'home' step does in --pane (One UI has no Home in a pane): Settings top level by default")
    lay = sp.add_parser("layout", help="Contralto builds multi-window layouts from fullscreen Home, then pane tasks")
    lay.add_argument("--ids", default="")
    lay.add_argument("--tag", default="run")
    a = ap.parse_args()
    if getattr(a, "bg", False):
        BG = True
    if getattr(a, "pane", None):
        if BG:
            raise SystemExit("--pane is a foreground mode; not with --bg")
        PANE, PANE_CLEAR = a.pane, a.pane_clear
    if a.cmd == "tier0":
        tier0(a)
    elif a.cmd == "brain":
        brain_run(a)
    elif a.cmd == "layout":
        layout_run(a)
