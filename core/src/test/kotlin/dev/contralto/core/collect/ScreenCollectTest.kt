package dev.contralto.core.collect

import dev.contralto.core.Bounds
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.brain.BrainPrompt
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScreenCollectTest {

    // ---- denylist / heuristic

    @Test fun denylistedPackagesAreSkipped() {
        val never = listOf(
            "jp.naver.line.android", "com.google.android.gm", "com.twitter.android", "com.x.android",
            "com.instagram.android", "com.facebook.katana", "com.facebook.anything", "com.whatsapp", "org.telegram.messenger",
            "com.discord", "com.Slack", "com.microsoft.office.outlook", "com.android.vending", "jp.co.rakuten.android",
            "jp.co.rakuten_bank.rakutenbank", "jp.ne.paypay.android.app", "com.google.android.apps.walletnfcrel",
            "jp.co.smbc.direct", "jp.co.mufg.bk.app", "jp.co.mizuhobank.mizuhoapp", "jp.co.japannetbank.smtapp",
            "jp.co.sbisec.android", "com.sbi.app", "jp.co.yuchobank.app", "com.google.android.apps.messaging",
            "com.samsung.android.messaging", "com.samsung.android.email.provider", "com.x8bit.bitwarden",
            "com.onepassword.android", "com.agilebits.onepassword", "com.google.android.apps.authenticator2",
            "com.azure.authenticator", "com.android.systemui", "com.android.permissioncontroller",
            "com.google.android.permissioncontroller", "dev.contralto.app", "dev.contralto.app.rtest",
        )
        for (p in never) assertNotNull(CollectPolicy.skipReason(p, ownPackage = "dev.contralto.app"), p)
    }

    @Test fun terminalsAgentsAndOwnToolsAreSkipped() {
        val never = listOf("com.termux", "com.termux.tasker", "dev.shelly.terminal", "com.android.virtualization.terminal",
            "in.sunilpaulmathew.ashell", "ai.closepaw",
            "ai.closepaw.vdprobe", "com.anthropic.claude", "codex.app", "com.example.myterminal", "org.foo.sshclient")
        for (p in never) assertNotNull(CollectPolicy.skipReason(p, ownPackage = "dev.contralto.app"), p)
    }

    @Test fun keywordHeuristicIsASecondNet() {
        // Not on any list and not caught by BlockedApps: only the keyword net stops them.
        val unknown = listOf(
            "com.example.payments", "com.foo.mailer", "com.foo.messages", "com.foo.chatapp", "com.foo.authy2",
            "com.foo.creditcard", "com.foo.coinbook", "jp.co.foo_sec.app", "jp.co.foosec", "com.foo.securities",
        )
        for (p in unknown) assertEquals("keyword", CollectPolicy.skipReason(p), p)
        // Caught by BlockedApps already (first net).
        for (p in listOf("com.example.mybank", "io.foo.wallet", "com.foo.cryptox")) assertEquals("blocked", CollectPolicy.skipReason(p), p)
    }

    @Test fun blockedAppsAndLabelsAndProtectedAreSkipped() {
        assertEquals("blocked", CollectPolicy.skipReason("com.chase.sig.android"))
        assertEquals("blocked", CollectPolicy.skipReason("com.example.neutral", label = "みんなの銀行"))
        assertEquals("protected", CollectPolicy.skipReason("com.google.android.youtube", protected = setOf("com.google.android.youtube")))
        assertEquals("no-package", CollectPolicy.skipReason(null))
    }

    @Test fun ordinaryAppsAreAllowed() {
        val ok = listOf(
            "com.android.settings", "com.android.chrome", "com.google.android.youtube", "com.google.android.apps.maps",
            "com.sec.android.app.launcher", "com.sec.android.gallery3d", "com.samsung.android.app.notes",
            "com.spotify.music", "com.google.android.apps.photos",
        )
        for (p in ok) assertNull(CollectPolicy.skipReason(p, label = "App", ownPackage = "dev.contralto.app"), p)
    }

    // ---- redaction

    private fun node(id: Int, parent: Int, text: String? = null, desc: String? = null, editable: Boolean = false,
                     clickable: Boolean = false, cls: String = "android.widget.TextView", rid: String? = null) =
        UiNode(id, parent, text = text, contentDescription = desc, resourceId = rid, className = cls,
            bounds = Bounds(0, id * 100, 1000, id * 100 + 90), clickable = clickable, editable = editable)

    private fun screen(vararg nodes: UiNode, pkg: String = "com.android.settings") =
        ScreenSnapshot(pkg, "$pkg.Main", 1000, 2000, listOf(node(0, -1, cls = "android.widget.FrameLayout").copy(bounds = Bounds(0, 0, 1000, 2000))) + nodes)

    @Test fun editableTextIsRedacted() {
        val s = screen(
            node(1, 0, text = "secret query", desc = "secret query", editable = true, cls = "android.widget.EditText"),
            node(2, 0, text = "Search", desc = "Search box hint", editable = false),
            node(3, 0, text = null, editable = true, cls = "android.widget.EditText"),
        )
        val r = ScreenRecord.redact(s)
        assertEquals(ScreenRecord.INPUT, r.nodes[1].text)
        assertEquals(ScreenRecord.INPUT, r.nodes[1].contentDescription)
        assertEquals("Search", r.nodes[2].text)
        assertNull(r.nodes[3].text)
        val line = ScreenRecord.encode(ScreenRecord.build(r, 1L))
        assertFalse(line.contains("secret"), line)
        assertTrue(line.contains(ScreenRecord.INPUT))
    }

    @Test fun editableDescriptionThatIsALabelIsKept() {
        val r = ScreenRecord.redact(screen(node(1, 0, text = "typed", desc = "Email address", editable = true)))
        assertEquals("Email address", r.nodes[1].contentDescription)
    }

    // ---- hash / dedupe

    @Test fun hashFollowsStructureNotTyping() {
        val a = ScreenRecord.redact(screen(node(1, 0, text = "Wi-Fi", clickable = true), node(2, 0, text = "abc", editable = true)))
        val b = ScreenRecord.redact(screen(node(1, 0, text = "Wi-Fi", clickable = true), node(2, 0, text = "abcdef", editable = true)))
        val c = ScreenRecord.redact(screen(node(1, 0, text = "Bluetooth", clickable = true), node(2, 0, text = "abc", editable = true)))
        assertEquals(ScreenRecord.structuralHash(a), ScreenRecord.structuralHash(b))
        assertNotEquals(ScreenRecord.structuralHash(a), ScreenRecord.structuralHash(c))
        assertEquals(16, ScreenRecord.structuralHash(a).length)
    }

    @Test fun gateRateLimitsAndDedupes() {
        val g = CollectGate()
        assertEquals(0, g.waitMs(1_000))
        g.captured(1_000)
        assertEquals(5_000, g.waitMs(1_000))
        assertEquals(2_000, g.waitMs(4_000))
        assertEquals(0, g.waitMs(6_000))
        assertTrue(g.fresh("p", "h1", 1_000))
        assertFalse(g.fresh("p", "h1", 1_000 + 9 * 60_000))   // same screen within 10 min
        assertTrue(g.fresh("q", "h1", 2_000))                   // another package
        assertTrue(g.fresh("p", "h2", 3_000))                   // another screen
        assertTrue(g.fresh("p", "h1", 4_000))                   // previous capture of p was h2
        assertTrue(g.fresh("p", "h1", 4_000 + 10 * 60_000))     // after 10 min
        g.reset()
        assertTrue(g.fresh("q", "h1", 2_001))
    }

    // ---- record format

    @Test fun recordCarriesTheBrainsNodeLines() {
        val s = screen(node(1, 0, text = "Wi-Fi", clickable = true, rid = "android:id/title"), node(2, 0, text = "Connected"))
        val rec = ScreenRecord.build(s, 1_766_000_000_000, "portrait", 600)
        val fmt = ScreenRecord.PromptFmt.DEFAULT
        val expected = BrainPrompt.promptNodes(s, fmt.maxNodes).map { BrainPrompt.line(it, 1000, 2000, fmt.normalized, fmt.centres) }
        assertEquals(expected, rec.nodes)
        assertTrue(rec.nodes[0].startsWith("[1]* Wi-Fi"), rec.nodes.toString())
        assertEquals(rec.nodes.size, rec.raw.size)
        assertEquals(80, rec.fmt.maxNodes)
        val line = ScreenRecord.encode(rec)
        assertFalse(line.contains('\n'))
        for (k in listOf("\"v\":1", "\"ts\":1766000000000", "\"pkg\":\"com.android.settings\"", "\"activity\":", "\"w\":1000",
            "\"h\":2000", "\"orientation\":\"portrait\"", "\"sw\":600", "\"nodes\":[", "\"raw\":[", "\"hash\":\"")) {
            assertTrue(line.contains(k), "$k in $line")
        }
        assertEquals(rec, ScreenRecord.decode(line))
    }

    // ---- store / size cap

    private fun tmpDir(): File = Files.createTempDirectory("contralto-collect").toFile()

    @Test fun storeAppendsJsonlAndCounts() {
        val dir = tmpDir()
        val st = CollectStore(dir)
        assertTrue(st.append("{\"a\":1}", 1_766_000_000_000))
        assertTrue(st.append("{\"a\":2}", 1_766_000_001_000))
        val f = File(dir, CollectStore.fileName(1_766_000_000_000))
        assertEquals(listOf("{\"a\":1}", "{\"a\":2}"), f.readLines())
        val s = st.status()
        assertEquals(2, s.samples); assertEquals(f.length(), s.bytes); assertEquals(1_766_000_001_000, s.lastMs); assertFalse(s.full)
        // A fresh store (process restart) scans the files.
        assertEquals(2, CollectStore(dir).status().samples)
        assertEquals(1, st.clear())
        assertEquals(0, st.status().samples)
        assertFalse(f.exists())
    }

    @Test fun storeStopsAtTheCap() {
        val dir = tmpDir()
        val line = "x".repeat(99) // 100 bytes with the newline
        val st = CollectStore(dir, capBytes = 1_000)
        repeat(10) { assertTrue(st.append(line, 0)) }
        assertFalse(st.append("y", 0))
        assertTrue(st.full()); assertTrue(st.status().full)
        assertEquals(1_000, st.status().bytes)
        assertEquals(10, st.status().samples)
        st.clear()
        assertFalse(st.full())
        assertTrue(st.append(line, 0))
    }

    @Test fun storeStopsForGoodOnceARecordDidNotFit() {
        val st = CollectStore(tmpDir(), capBytes = 2_000)
        assertTrue(st.append("x".repeat(999), 0))
        assertFalse(st.append("x".repeat(1_500), 0))
        assertFalse(st.append("small", 0)) // stopped, even though it would fit
        assertTrue(st.status().full)
    }
}
