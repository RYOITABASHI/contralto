"""Unit tests for the e2e harness's task cleanup (no device): python -m unittest prototype/test_e2e_tasks.py"""
import os, sys, unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import e2e_app as e  # noqa: E402

BEFORE = """ACTIVITY MANAGER RECENT TASKS (dumpsys activity recents)
  Recent tasks:
  * Recent #0: Task{a1 #101 type=home A=10045:com.example.launcher U=0 visible=true sz=1}
    realActivity=com.example.launcher/.Home
  * Recent #1: Task{b2 #102 type=standard A=10123:com.android.chrome U=0 visible=false sz=1}
    realActivity=com.android.chrome/com.google.android.apps.chrome.Main
  * Recent #2: Task{c3 #103 type=standard A=10200:com.android.settings U=0 visible=false sz=1}
    realActivity=com.android.settings/.Settings
"""

AFTER = BEFORE.replace("  Recent tasks:\n", """  Recent tasks:
  * Recent #0: Task{d4 #110 type=standard A=10300:com.sec.android.app.popupcalculator U=0 visible=false sz=1}
    realActivity=com.sec.android.app.popupcalculator/.Calculator
  * Recent #1: Task{e5 #111 type=standard A=10301:com.sec.android.app.clockpackage U=0 visible=false sz=1}
    realActivity={com.sec.android.app.clockpackage/com.sec.android.app.clockpackage.ClockPackage}
  * Recent #2: Task{f6 #112 type=standard A=10400:com.twitter.android U=0 visible=false sz=1}
    realActivity=com.twitter.android/.StartActivity
  * Recent #3: Task{g7 #113 type=standard A=10500:dev.contralto.app U=0 visible=false sz=1}
    realActivity=dev.contralto.app/.MainActivity
  * Recent #4: Task{h8 #114 type=standard I=com.android.settings/.SubSettings U=0 visible=false sz=1}
""")

OURS = {"com.example.launcher", "dev.contralto.app", "com.android.settings", "com.android.chrome",
        "com.sec.android.app.clockpackage", "com.sec.android.app.popupcalculator"}
KEEP = {"com.example.launcher", "dev.contralto.app"}


class TaskCleanupTest(unittest.TestCase):
    def test_parse(self):
        t = e.parse_recents(AFTER)
        self.assertEqual(t[101], "com.example.launcher")
        self.assertEqual(t[111], "com.sec.android.app.clockpackage")  # realActivity={...}
        self.assertEqual(t[114], "com.android.settings")  # no realActivity line: I= on the task line
        self.assertEqual(len(t), 8)

    def test_only_new_tasks_of_our_apps(self):
        todo = e.harness_tasks(e.parse_recents(BEFORE), e.parse_recents(AFTER), OURS, KEEP)
        # 110 calculator, 111 clock, 114 a new Settings task; not 102/103 (existed before: the owner's),
        # not 112 (another automation's app), not 113 (Contralto itself), not 101 (Home).
        self.assertEqual(todo, [110, 111, 114])

    def test_nothing_new_nothing_removed(self):
        b = e.parse_recents(BEFORE)
        self.assertEqual(e.harness_tasks(b, b, OURS, KEEP), [])

    def test_unknown_package_is_never_removed(self):
        self.assertEqual(e.harness_tasks({}, {120: None}, OURS, KEEP), [])

    def test_unreadable_before_skips_cleanup(self):
        self.assertEqual(e.cleanup_tasks(None, KEEP), (0, 0))

    def test_empty_dump_reads_as_unknown(self):
        real = e.sh
        try:
            e.sh = lambda cmd, timeout=60: ""  # adb hiccup: no output
            self.assertIsNone(e.recent_tasks())
        finally:
            e.sh = real


if __name__ == "__main__":
    unittest.main()
