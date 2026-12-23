package dev.contralto.core.i18n

import dev.contralto.core.Action
import dev.contralto.core.AppEntry
import dev.contralto.core.Direction
import dev.contralto.core.Resolution
import dev.contralto.core.rules.AppChoice
import dev.contralto.core.rules.CommandPlanner
import dev.contralto.core.rules.CommandText
import dev.contralto.core.rules.CrossApp
import dev.contralto.core.rules.Intent
import dev.contralto.core.rules.IntentParser
import dev.contralto.core.rules.PlanStep
import dev.contralto.core.rules.RuleResolver
import dev.contralto.core.rules.S1Fixtures
import dev.contralto.core.safety.ToggleGuard
import dev.contralto.core.safety.UserLimits
import dev.contralto.core.voice.StopWords
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** English tier 0: the same intents as the Japanese tests (IntentParserTest, CommandPlannerTest, …), said in English. */
class EnglishRulesTest {
    private val en = Lang.EN
    private fun p(s: String) = IntentParser.parse(s, en)

    /** A phone whose device language is English (Samsung labels). */
    private val apps = listOf(
        AppEntry("Settings", "com.android.settings"),
        AppEntry("Camera", "com.sec.android.app.camera"),
        AppEntry("Clock", "com.sec.android.app.clockpackage"),
        AppEntry("Calculator", "com.sec.android.app.popupcalculator"),
        AppEntry("Chrome", "com.android.chrome"),
        AppEntry("YouTube", "com.google.android.youtube"),
        AppEntry("YT Music", "com.google.android.apps.youtube.music"),
        AppEntry("Gallery", "com.sec.android.gallery3d"),
        AppEntry("Calendar", "com.samsung.android.calendar"),
        AppEntry("Gmail", "com.google.android.gm"),
        AppEntry("LINE", "jp.naver.line.android"),
    )
    private val calcPkg = "com.sec.android.app.popupcalculator"
    private val r = RuleResolver { LangDetect.decide(it, Lang.EN) }
    private val empty = S1Fixtures.Builder().build()

    private fun one(res: Resolution): Action {
        assertIs<Resolution.Resolved>(res, "expected Resolved but was $res")
        return res.actions.single()
    }

    @Test fun startingAStopwatchIsNotOpeningTheClock() {
        // 2026-12-23: Clock was opened and "ok" reported; the stopwatch stood at 0.
        for (s in listOf("start the stopwatch", "start stopwatch", "run the timer", "start a 5 minute timer", "start my alarm")) {
            for (l in listOf(Lang.EN, Lang.JA)) assertFalse(IntentParser.parse(s, l) is Intent.Open, "$l $s")
            assertFalse(r.resolve(s, empty, apps) is Resolution.Resolved, s)
        }
        assertEquals(Intent.Open("clock"), p("start clock"))
        assertEquals(Intent.Open("stopwatch"), p("open the stopwatch"))
        assertFalse(IntentParser.parse("启动秒表", Lang.ZH) is Intent.Launch)
    }

    @Test fun cleanStripsEnglishFillers() {
        assertEquals("open settings", CommandText.clean("Hey koe, can you open settings please?", en))
        assertEquals("open the camera", CommandText.clean("Um, I'd like to open the camera.", en))
        assertEquals("go back", CommandText.clean("OK go back, thanks", en))
        assertEquals("type Hello World", CommandText.clean("could you please type Hello World", en))
        // The key is language-neutral.
        assertEquals(CommandText.commandKey("Open Settings"), CommandText.commandKey("open settings please"))
    }

    @Test fun launch() {
        assertEquals(Intent.Open("settings"), p("open settings"))
        assertEquals(Intent.Open("camera"), p("Open the camera app"))
        assertEquals(Intent.Launch("clock"), p("launch the clock"))
        assertEquals(Intent.Open("YouTube"), p("Hey, can you open YouTube for me?"))
        assertEquals(Intent.Open("Display"), p("go to Display"))
        assertEquals(Intent.Open("Chrome"), p("start up Chrome"))
    }

    @Test fun tap() {
        assertEquals(Intent.Tap("Wi-Fi"), p("tap Wi-Fi"))
        assertEquals(Intent.Tap("OK"), p("click the OK button"))
        assertEquals(Intent.Tap("Save"), p("press Save"))
        assertEquals(Intent.Tap("7"), p("tap 7"))
        assertEquals(Intent.Tap("Sounds and vibration"), p("tap Sounds and vibration")) // "and" inside a label
        assertEquals(Intent.Tap("Timer"), p("select the Timer tab"))
    }

    @Test fun backAndHome() {
        for (s in listOf("back", "go back", "Go back.", "go back one screen", "previous screen", "press the back button")) assertEquals(Intent.Back, p(s), s)
        for (s in listOf("home", "go home", "go to the home screen", "take me home", "home screen", "press home")) assertEquals(Intent.Home, p(s), s)
    }

    @Test fun scroll() {
        assertEquals(Intent.Scroll(Direction.DOWN), p("scroll down"))
        assertEquals(Intent.Scroll(Direction.UP), p("scroll up a bit"))
        assertEquals(Intent.Scroll(Direction.DOWN), p("scroll"))
        assertEquals(Intent.Scroll(Direction.RIGHT), p("scroll right"))
        assertEquals(Intent.Scroll(Direction.DOWN), p("page down"))
        assertEquals(Intent.Scroll(Direction.UP), p("go up"))
    }

    @Test fun type() {
        assertEquals(Intent.Type("hello world"), p("type hello world"))
        assertEquals(Intent.Type("ramen", field = "search"), p("type ramen into the search field"))
        assertEquals(Intent.Type("tokyo", field = "search"), p("in the search box, type tokyo"))
        assertEquals(Intent.Type("Good morning"), p("type \"Good morning\""))
        // Typing wins over the verbs inside the text.
        assertEquals(Intent.Type("open settings"), p("type open settings"))
        // A limit the user adds is not part of the text (UserLimits keeps Enter off).
        assertEquals(Intent.Type("memo"), p("type memo but don't submit"))
        assertTrue(UserLimits.forbidsSubmit("type memo but don't submit"))
        assertTrue(UserLimits.forbidsSubmit("enter the title without pressing send"))
    }

    @Test fun openUrl() {
        assertEquals(Intent.OpenUrl("example.com", "Chrome"), p("open example.com in Chrome"))
        assertEquals(Intent.OpenUrl("example.com", "Chrome"), p("in Chrome, open example.com"))
        assertEquals(Intent.OpenUrl("https://wikipedia.org/wiki/Android", null), p("go to https://wikipedia.org/wiki/Android"))
        assertEquals(Intent.OpenUrl("example.com", null), p("example.com"))
        val res = r.resolve("open example.com in Chrome", S1Fixtures.settings, apps)
        assertEquals(listOf<Action>(Action.OpenUrl("https://example.com", "com.android.chrome")), (res as Resolution.Resolved).actions)
        assertIs<Intent.Type>(p("type example.com"))
    }

    @Test fun questionsAndMultiStepAreUnknown() {
        for (s in listOf(
            "what is on the screen", "is Wi-Fi on?", "which one is the cheapest", "open the cheapest ramen shop",
            "open settings and tap Wi-Fi", "find a ramen shop", "", ".",
        )) assertIs<Intent.Unknown>(p(s), s)
    }

    @Test fun toggleQuestionsAreNotChanges() {
        assertFalse(ToggleGuard.asksForChange("is Wi-Fi on?"))
        assertFalse(ToggleGuard.asksForChange("check whether Bluetooth is on"))
        assertFalse(ToggleGuard.asksForChange("tell me if dark mode is enabled"))
        assertTrue(ToggleGuard.asksForChange("turn on Wi-Fi"))
        assertTrue(ToggleGuard.asksForChange("switch dark mode off"))
    }

    @Test fun resolverLaunchesByEnglishLabels() {
        val cases = mapOf(
            "open settings" to "com.android.settings",
            "open the camera" to "com.sec.android.app.camera",
            "launch calculator" to calcPkg,
            "open Chrome" to "com.android.chrome",
            "open YouTube Music" to "com.google.android.apps.youtube.music",
            "open the gallery app" to "com.sec.android.gallery3d",
            // Japanese speech still works on an English phone.
            "設定を開いて" to "com.android.settings",
            "電卓開いて" to calcPkg,
        )
        for ((cmd, pkg) in cases) assertEquals(Action.LaunchApp(pkg), one(r.resolve(cmd, empty, apps)), cmd)
    }

    @Test fun resolverTapsAndTypes() {
        val b = S1Fixtures.Builder()
        val row = b.add(text = null, clickable = true)
        b.add(parent = row, text = "Display")
        val sound = b.add(text = null, clickable = true)
        b.add(parent = sound, text = "Sounds and vibration")
        val s = b.build()
        assertEquals(Action.ClickNode(row), one(r.resolve("tap Display", s, apps)))
        assertEquals(Action.ClickNode(sound), one(r.resolve("tap sounds and vibration", s, apps)))
        assertEquals(Action.ClickNode(row), one(r.resolve("open Display", s, apps))) // not an app → on screen
        assertEquals(Action.Back, one(r.resolve("go back", s, apps)))
        assertEquals(Action.Scroll(Direction.DOWN), one(r.resolve("scroll down", s, apps)))

        val f = S1Fixtures.Builder()
        f.add(hint = "Name", cls = "android.widget.EditText", editable = true)
        val search = f.add(hint = "Search", cls = "android.widget.EditText", editable = true)
        assertEquals(Action.TypeText(search, "ramen"), one(r.resolve("type ramen into the search field", f.build(), apps)))
    }

    @Test fun inAppTargetIsNotAnOffScreenItem() {
        // "open Display in Settings" alone is a plan (two steps); the resolver must not scroll for "Display in Settings".
        val hint = (r.resolve("open Display in Settings", S1Fixtures.settings, apps) as Resolution.NeedsBrain).hint
        assertFalse(hint.contains("screen-miss"), hint)
    }

    @Test fun leadingApp() {
        assertEquals("com.google.android.youtube", RuleResolver.leadingApp("search for cats on YouTube", apps, en)?.packageName)
        assertEquals("com.android.settings", RuleResolver.leadingApp("in Settings, find the battery level", apps, en)?.packageName)
        assertEquals("com.android.chrome", RuleResolver.leadingApp("open Chrome and read the top headline", apps, en)?.packageName)
        assertNull(RuleResolver.leadingApp("type hello in the search field", apps, en))
    }

    // ---------------------------------------------------------------- plans

    private fun plan(c: String) = CommandPlanner.plan(c, apps, en)
    private fun rule(c: String, optional: Boolean = false) = PlanStep.Rule(c, optional)

    @Test fun urlThenQuestion() {
        val p = plan("open example.com in Chrome, then tell me the page title")!!
        assertEquals(listOf(rule("open example.com in Chrome"), PlanStep.Brain("tell me the page title")), p.steps)
        assertNull(plan("open example.com in Chrome"))
    }

    @Test fun appThenItemThenItem() {
        val p = plan("open Display in Settings, then tap the Screen mode item")!!
        assertEquals(listOf(PlanStep.Act(Action.LaunchApp("com.android.settings")), rule("「Display」を押して"), rule("「Screen mode」を押して")), p.steps)
        assertTrue(p.ruleOnly)
        val q = plan("in the Clock app, open the Stopwatch tab")!!
        assertEquals(listOf(PlanStep.Act(Action.LaunchApp("com.sec.android.app.clockpackage")), rule("「Stopwatch」を押して")), q.steps)
        val s = plan("open settings and then tap Wi-Fi")!!
        assertEquals(listOf(rule("open settings"), rule("「Wi-Fi」を押して")), s.steps)
        val t = plan("open settings, tap Connections and tap Wi-Fi")!!
        assertEquals(listOf(rule("open settings"), rule("「Connections」を押して"), rule("「Wi-Fi」を押して")), t.steps)
    }

    @Test fun laterOpenClauseTapsOnScreen() {
        assertEquals(listOf(rule("open the clock"), rule("「Timer」を押して")), plan("open the clock, then open Timer")!!.steps)
    }

    @Test fun nothingToSplit() {
        for (c in listOf("open settings", "is Wi-Fi on?", "tell me the page title", "go back", "open Wi-Fi settings",
            "tap Sounds and vibration", "type salt and pepper")) assertNull(plan(c), c)
    }

    @Test fun questionFirstGoesToTheBrainWhole() {
        assertNull(plan("tell me the page title, then go back"))
    }

    @Test fun arithmetic() {
        val p = plan("calculate 12 times 3 on the calculator")!!
        assertEquals(listOf(
            PlanStep.Act(Action.LaunchApp(calcPkg)), rule("「クリア」を押して", optional = true),
            rule("「1」を押して"), rule("「2」を押して"), rule("「かける」を押して"), rule("「3」を押して"),
            rule("「イコール」を押して"), PlanStep.ReadCalculator("36"),
        ), p.steps)
        fun answer(c: String) = (plan(c)?.steps?.last() as? PlanStep.ReadCalculator)?.expected
        assertEquals("25", answer("on the calculator, 100 divided by 4"))
        assertEquals("14", answer("calculate 2 plus 3 times 4"))
        assertEquals("1.5", answer("use the calculator to compute 3 ÷ 2"))
        assertEquals("-7", answer("what is 3 minus 10 on the calculator"))
        assertEquals("170", answer("on the calculator, multiply 17 by 10"))
        assertEquals("8", answer("calculate: add 5 and 3"))
        assertEquals("6", answer("in Calculator, subtract 4 from 10"))
        assertEquals("25", answer("divide 100 by 4 in the calculator"))
        // Not arithmetic: no operator, no calculator and no "calculate", another app.
        assertNull(answer("calculate 12 on the calculator"))
        assertNull(answer("12 times 3"))
        assertNull(answer("what is 12 times 3"))
        assertNull(answer("12 times 3 in Settings"))
        assertNull(plan("open the calculator"))
    }

    @Test fun goalInAnAppRunsWithoutTheBrain() {
        val goal = CommandPlanner.inAppPrefix("Calculator", en) + "17 times 10"
        assertEquals("170", (plan(goal)?.steps?.last() as? PlanStep.ReadCalculator)?.expected)
        assertEquals("電卓で17に10をかける", CommandPlanner.inAppPrefix("電卓", Lang.JA) + "17に10をかける")
    }

    @Test fun goalPlace() {
        assertEquals("About phone", CommandPlanner.goalPlace("in About phone, read the model name", en))
        assertEquals("Alarm", CommandPlanner.goalPlace("open the Alarm tab and read the first time", en))
        assertNull(CommandPlanner.goalPlace("read the next alarm time", en))
        assertNull(CommandPlanner.goalPlace("type {model} in the address bar", en))
    }

    // ---------------------------------------------------------------- cross-app

    @Test fun crossApp() {
        assertTrue(CrossApp.isCrossApp("read the model name in Settings and type it in Chrome", apps, en))
        assertTrue(CrossApp.isCrossApp("read the email in Gmail and add it to my calendar", apps, en))
        assertFalse(CrossApp.isCrossApp("open the Timer tab in the clock", apps, en))
        assertFalse(CrossApp.isCrossApp("open Display in Settings, then tap Screen mode", apps, en))
        assertFalse(CrossApp.isCrossApp("is Wi-Fi on?", apps, en))
        // Whole words only: LINE is not in "online", Clock is not in "o'clock"-less words.
        assertFalse(CrossApp.isCrossApp("open Chrome and check the online status", apps, en))
        assertFalse(CrossApp.isCrossApp("calculate 12 times 3 on the calculator", apps, en))
    }

    // ---------------------------------------------------------------- which app? / yes / no

    private val tubes = listOf(
        AppEntry("YouTube", "com.google.android.youtube"),
        AppEntry("YouTube", "com.google.android.youtube.tv"),
        AppEntry("YouTube", "com.google.android.apps.youtube.kids"),
    )

    @Test fun chooser() {
        val q = assertNotNull(AppChoice.ambiguousLaunch("open YouTube", tubes, en))
        assertEquals("There are 3 apps called YouTube: 1, youtube; 2, tv; 3, kids. Which one?", AppChoice.question(q, en))
        for ((t, i) in listOf("the first one" to 0, "first" to 0, "number 2" to 1, "the second one" to 1, "2nd" to 1,
            "third" to 2, "the last one" to 2, "kids" to 2, "the TV one" to 1)) {
            assertEquals(AppChoice.Answer.Pick(i), AppChoice.parseAnswer(t, q), t)
        }
        assertIs<AppChoice.Answer.Cancel>(AppChoice.parseAnswer("never mind", q))
        assertIs<AppChoice.Answer.Unclear>(AppChoice.parseAnswer("hmm", q))
        val music = listOf(AppEntry("YouTube", "com.google.android.youtube"), AppEntry("YT Music", "com.google.android.apps.youtube.music"))
        val mq = AppChoice.Question("youtube", music, AppChoice.hints(music))
        assertEquals(AppChoice.Answer.Pick(1), AppChoice.parseAnswer("YouTube Music", mq))
    }

    @Test fun yesNoStop() {
        for (s in listOf("yes", "Yes please", "go ahead", "sure", "OK", "do it")) assertTrue(StopWords.isYes(s), s)
        for (s in listOf("no", "No thanks", "don't", "not now", "cancel")) assertTrue(StopWords.isNo(s), s)
        for (s in listOf("stop", "Stop it", "cancel", "wait", "never mind")) assertTrue(StopWords.isStop(s), s)
        for (s in listOf("open the stopwatch", "stop the timer", "yes open it")) {
            assertFalse(StopWords.isStop(s) || StopWords.isYes(s), s)
        }
    }
}
