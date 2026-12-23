"""Unit tests for the e2e harness's split-pane mode (no device): python -m unittest prototype/test_e2e_pane.py"""
import os, sys, unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import e2e_app as e  # noqa: E402


def stack(*roots):
    out = []
    for rid, disp, kids in roots:
        out.append(f"RootTask id={rid} bounds=[0,0][1856,2160] displayId={disp} userId=0")
        out.append(" configuration={... mWindowingMode=multi-window ...}")
        for tid, pkg, b, vis in kids:
            act = ".Settings" if pkg == "com.android.settings" else ".Main"
            out.append(f"  taskId={tid}: {pkg}/{act} bounds=[{b[0]},{b[1]}][{b[2]},{b[3]}] userId=0 visible={'true' if vis else 'false'} topActivity=x")
    return "\n".join(out)


C = "com.anthropic.claude"
CALC = "com.sec.android.app.popupcalculator"
L, R = (0, 0, 922, 2160), (934, 0, 1856, 2160)
UNFOLDED = stack((1, 0, [(10, "com.example.home", (0, 0, 1856, 2160), False)]),
                 (4, 0, [(480, CALC, L, True), (481, C, R, True)]))
COVER = stack((4, 0, [(480, C, (0, 0, 968, 1180), True), (481, "com.android.settings", (0, 1196, 968, 2376), True)]))


# One UI 3-way split: Claude full height on the left, the right column split top / bottom.
SETTINGS = "com.android.settings"
THREE = stack((4, 0, [(480, C, (0, 0, 920, 2160), True), (481, CALC, (937, 0, 1856, 1072), True),
                      (482, SETTINGS, (937, 1089, 1856, 2160), True)]))


class PaneLayoutTest(unittest.TestCase):
    def test_three_pane_column(self):
        self.assertEqual(481, e.pane_layout(THREE, "top")[0][0])
        self.assertEqual(482, e.pane_layout(THREE, "bottom")[0][0])
        w, why = e.pane_layout(THREE, "right")
        self.assertIsNone(w)
        self.assertIn("use --pane top|bottom", why)
        self.assertIn("name a side", e.pane_layout(THREE, "auto")[1])
        self.assertIn("no pane left", e.pane_layout(THREE, "left")[1])

    def test_unfolded_left_pane_with_claude_right(self):
        w, why = e.pane_layout(UNFOLDED, "left")
        self.assertIsNone(why)
        self.assertEqual((480, CALC), w[:2])
        self.assertEqual(".Main", w[3])

    def test_never_the_claude_pane(self):
        w, why = e.pane_layout(UNFOLDED, "right")
        self.assertIsNone(w)
        self.assertIn("no pane right", why)

    def test_cover_screen_is_top_bottom(self):
        w, _ = e.pane_layout(COVER, "bottom")
        self.assertEqual("com.android.settings", w[1])
        w, why = e.pane_layout(COVER, "left")
        self.assertIsNone(w)
        self.assertIn("top|bottom", why)
        w, why = e.pane_layout(UNFOLDED, "top")
        self.assertIn("left|right", why)

    def test_claude_must_be_visible_and_screen_split(self):
        full = stack((4, 0, [(481, C, (0, 0, 1856, 2160), True)]))
        self.assertIn("not split", e.pane_layout(full, "left")[1])
        no_claude = stack((4, 0, [(480, CALC, L, True)]))
        self.assertIn("not visible", e.pane_layout(no_claude, "left")[1])
        hidden = stack((4, 0, [(480, CALC, L, True), (481, C, R, False)]))
        self.assertIn("not visible", e.pane_layout(hidden, "left")[1])

    def test_auto_any_arrangement_and_ratio(self):
        self.assertEqual(480, e.pane_layout(UNFOLDED, "auto")[0][0])
        self.assertEqual(481, e.pane_layout(COVER, "auto")[0][0])
        uneven = stack((4, 0, [(481, C, (0, 0, 1856, 500), True), (480, CALC, (0, 512, 1856, 2160), True)]))  # unfolded, stacked 25/75
        self.assertEqual(480, e.pane_layout(uneven, "auto")[0][0])
        self.assertEqual(480, e.pane_layout(uneven, "bottom")[0][0])
        three = stack((4, 0, [(481, C, (0, 0, 600, 2160), True), (480, CALC, (612, 0, 1200, 2160), True),
                              (482, "com.android.settings", (1212, 0, 1856, 2160), True)]))
        self.assertIn("name a side", e.pane_layout(three, "auto")[1])
        self.assertEqual(482, e.pane_layout(three, "right")[0][0])

    def test_popup_over_claude_is_not_a_pane(self):
        pop = stack((4, 0, [(481, C, (0, 0, 1856, 2160), True)]), (5, 0, [(490, CALC, (300, 300, 900, 1200), True)]))
        w, why = e.pane_layout(pop, "left")
        self.assertIsNone(w)
        self.assertIsNone(e.pane_layout(pop, "auto")[0])

    def test_other_displays_are_ignored(self):
        vd = stack((4, 0, [(480, CALC, L, True), (481, C, R, True)]), (9, 9, [(500, "com.android.settings", (0, 0, 900, 900), True)]))
        self.assertEqual([480, 481], [t[0] for t in e.visible_tasks(vd)])


class LayoutStateTest(unittest.TestCase):
    FULL = (0, 0, 1856, 2160)

    def test_states(self):
        self.assertEqual(("split", [CALC, C]), e.layout_state(UNFOLDED, self.FULL))
        self.assertEqual(("split", [C, "com.android.settings"]), e.layout_state(COVER, (0, 0, 968, 2376)))
        pop = stack((4, 0, [(481, "com.example.home", self.FULL, True)]), (5, 0, [(490, CALC, (300, 300, 900, 1200), True)]))
        self.assertEqual(("popup", CALC), e.layout_state(pop, self.FULL))
        home = stack((1, 0, [(10, "com.example.home", self.FULL, True)]))
        self.assertEqual(("full", "com.example.home"), e.layout_state(home, self.FULL))

    def test_expectations(self):
        self.assertTrue(e.layout_ok(("split", [CALC, C]), ("split", [CALC, C]), None))
        self.assertFalse(e.layout_ok(("split", [C, CALC]), ("split", [CALC, C]), None))
        self.assertTrue(e.layout_ok(("full", "h"), ("unchanged", None), ("full", "h")))
        self.assertTrue(e.claude_in_pane(UNFOLDED, self.FULL))
        self.assertFalse(e.claude_in_pane(stack((4, 0, [(481, C, self.FULL, True)])), self.FULL))


class ResumedTest(unittest.TestCase):
    def test_top_activity_per_task(self):
        d = """        topResumedActivity=ActivityRecord{93752565 u0 com.anthropic.claude/.mainactivity.MainActivity t48119}
        topResumedActivity=ActivityRecord{162636572 u0 com.android.settings/.SubSettings t48204}
  ResumedActivity: ActivityRecord{93752565 u0 com.anthropic.claude/.mainactivity.MainActivity t48119}"""
        r = e.resumed_activities(d)
        self.assertEqual("com.android.settings.SubSettings", r[48204])
        self.assertFalse(e.is_pane_home((48204, "com.android.settings", R, r[48204])))


class PaneModeRulesTest(unittest.TestCase):
    def setUp(self):
        self.sent = []
        self.ops = []
        self._sh, self._op = e.sh, e.contralto_op
        e.sh = lambda cmd, timeout=60: (self.sent.append(cmd), UNFOLDED if cmd == "am stack list" else "")[1]
        e.contralto_op = lambda op, wait=True, timeout=30: self.ops.append(op)
        e.PANE, e.PANE_CLEAR, e.BG = "left", "skip", False
        self._sleep = e.time.sleep
        e.time.sleep = lambda s: None

    def tearDown(self):
        e.sh, e.contralto_op = self._sh, self._op
        e.time.sleep = self._sleep
        e.PANE, e.PANE_CLEAR = None, "launch-settings"

    def test_no_keyevents_ever(self):
        e.screen_home()
        e.screen_back()
        e.setup([("home",), ("start", CALC + "/.Calculator")])
        self.assertFalse([c for c in self.sent if "keyevent" in c or c.startswith("am start")])
        self.assertEqual(["back", "launch:" + CALC], self.ops)  # skip: 'home' does nothing; Back through Contralto

    def test_pane_home_is_settings_top_level(self):
        e.PANE_CLEAR = "launch-settings"
        states = [(480, CALC, L, ".Main"), (480, "com.android.settings", L, ".SubSettings"),
                  (480, "com.android.settings", L, "com.android.settings.Settings")]
        orig = e.work_pane
        e.work_pane = lambda: (states.pop(0) if len(states) > 1 else states[0], None)
        try:
            e.screen_home()
        finally:
            e.work_pane = orig
        self.assertEqual(["launch:com.android.settings", "back"], self.ops)
        self.assertFalse([c for c in self.sent if "keyevent" in c or c.startswith("am start")])
        self.assertTrue(e.is_pane_home((1, "com.android.settings", L, ".Settings")))
        self.assertFalse(e.is_pane_home((1, "com.android.settings", L, ".SubSettings")))

    def test_clear_with_back_goes_through_contralto(self):
        e.PANE_CLEAR = "back"
        e.screen_home()
        self.assertEqual(["back"], self.ops)

    def test_busy_rule_is_the_split_layout(self):
        saved = (e.screen_size, e.keyguard_showing, e.thermal_status, e.time.sleep, e.OURS, e.SIZE0)
        polls = []
        layouts = [(None, "the Claude app is not visible on display 0"), ((480, "com.twitter.android", L), None), ((480, CALC, L), None)]
        try:
            e.screen_size, e.keyguard_showing, e.thermal_status = (lambda: "1856x2160"), (lambda: False), (lambda: 0)
            e.time.sleep = lambda s: polls.append(s)
            e.OURS, e.SIZE0 = {CALC}, None
            orig = e.work_pane
            e.work_pane = lambda: layouts.pop(0)
            self.assertTrue(e.wait_idle())  # waited for Claude, then for the owner's app to leave the work pane
            self.assertEqual([15, 15], polls)
        finally:
            e.work_pane = orig
            e.screen_size, e.keyguard_showing, e.thermal_status, e.time.sleep, e.OURS, e.SIZE0 = saved

    def test_foreground_is_the_work_pane(self):
        self.assertEqual((CALC, None), e.foreground())


if __name__ == "__main__":
    unittest.main()
