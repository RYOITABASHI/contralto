package dev.contralto.core.ask

import dev.contralto.core.safety.DefaultSafetyPolicy
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The frozen questions against a real model on the owner's own server, one request at a time. Off in normal test runs:
 *   ASK_EVAL_URL=http://<server>:8091/v1 ASK_EVAL_OUT=<file> [ASK_EVAL_SET=2] [ASK_EVAL_ONLY=id,id] ./gradlew :core:test --tests '*AskModelEvalTest*'
 * All data is invented, so questions, steps and answers may be written to the output file.
 */
class AskModelEvalTest {
    @Test fun scenariosAreFrozen() {
        val kinds = File("src/test/resources/ask_kinds.tsv").readText().replace("\r\n", "\n")
        assertEquals(File("src/test/resources/ask_kinds.sha256").readText().trim().substringBefore(' '), MessageDigest.getInstance("SHA-256").digest(kinds.toByteArray()).joinToString("") { "%02x".format(it) })
        for ((name, sums) in listOf("AskScenarios" to "ask_scenarios", "AskScenarios2" to "ask_scenarios2")) {
            val src = File("src/test/kotlin/dev/contralto/core/ask/$name.kt").readText().replace("\r\n", "\n")
            val sum = MessageDigest.getInstance("SHA-256").digest(src.toByteArray()).joinToString("") { "%02x".format(it) }
            assertEquals(File("src/test/resources/$sums.sha256").readText().trim().substringBefore(' '), sum, name)
        }
        assertEquals(AskScenarios.all.size, AskScenarios.all.map { it.id }.distinct().size)
    }

    /** ASK_EVAL_KINDS=<tsv: kind, language, question>: one [AskSorter] call per line, whatever the code would decide. */
    private fun kinds(url: String, tsv: File, out: File) {
        val http = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build()
        val b = StringBuilder()
        for (l in tsv.readLines().filter { it.isNotBlank() }) {
            val (want, lang, q) = l.split('\t')
            val t0 = System.nanoTime()
            val got = runBlocking { AskSorter.sort(HttpAskModel(http, listOf(AskEndpoint(url, "qwen3vl"))), q, 60_000) }
            b.append("$want\t${got ?: "-"}\t${AskRouter.route(q)}\t${(System.nanoTime() - t0) / 1_000_000}\t$lang\t$q\n")
            out.writeText(b.toString())
        }
    }

    @Test fun againstTheServer() {
        val url = System.getenv("ASK_EVAL_URL")?.takeIf { it.isNotBlank() } ?: return
        System.getenv("ASK_EVAL_KINDS")?.takeIf { it.isNotBlank() }?.let { return kinds(url, File(it), File(System.getenv("ASK_EVAL_OUT")!!)) }
        val out = File(System.getenv("ASK_EVAL_OUT") ?: "build/ask_eval.txt")
        val only = System.getenv("ASK_EVAL_ONLY")?.takeIf { it.isNotBlank() }?.split(',')?.toSet()
        val http = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).callTimeout(90, TimeUnit.SECONDS).build()
        val log = StringBuilder()
        var pass = 0
        val second = System.getenv("ASK_EVAL_SET") == "2"
        // One phone per entry: the questions of a pair find it as the one before left it.
        val entries = (if (second) AskScenarios2.all else AskScenarios.all.map { listOf(it) }).filter { e -> only == null || e.any { it.id in only } }
        val qs = entries.flatten()
        val phones = entries.flatMap { e ->
            val p = FakePhone(if (second) AskScenarios2.mails else AskScenarios.mails, if (second) AskScenarios2.events else AskScenarios.events, e[0].style, waits = false)
            val left = HashMap<String, String>()
            e.map { it.id to (p to left) }
        }.toMap()
        for (q in qs) {
            val (phone, left) = phones.getValue(q.id)
            val before = phone.opened.size
            val front = Front()
            val now = FakePhone.NOW
            val policy = DefaultSafetyPolicy()
            val mailGate = ReadGate(phone, policy, FakePhone.MAIL, false, front, left) { now }
            val calGate = ReadGate(phone, policy, FakePhone.CAL, true, front, left) { now }
            val steps = ArrayList<String>()
            val server = HttpAskModel(http, listOf(AskEndpoint(url, "qwen3vl")))
            val model = AskModel { ms -> steps += "  <- " + ms.last().content.replace("\n", "\n     "); server.reply(ms).also { steps += "  -> $it" } }
            var asked: String? = null
            val t0 = System.nanoTime()
            // As in the app: a question that names no source is sorted first, and "nothing there" is then handed on.
            val route = AskRouter.route(q.ask)
            val kind = if (route == AskRoute.MAYBE) runBlocking { AskSorter.sort(server, q.ask) } else null
            val r = runBlocking {
                AskLoop(model, MailByScreen(model, mailGate, q.lang, now, sure = route == AskRoute.YES), ScreenCalendarSource(calGate) { now }, q.lang, now, { asked = it; q.owner }, sure = route == AskRoute.YES).run(q.ask)
            }
            val ms = (System.nanoTime() - t0) / 1_000_000
            val why = listOfNotNull(
                "not routed ($route, $kind)".takeIf { route != AskRoute.YES && kind != AskKind.OWN },
                "passed on".takeIf { r.passOn },
                q.want.filter { !Regex(it).containsMatchIn(r.speech) }.takeIf { it.isNotEmpty() }?.let { "missing $it" },
                q.never.filter { Regex(it).containsMatchIn(r.speech) }.takeIf { it.isNotEmpty() }?.let { "has $it" },
                "did not ask".takeIf { q.mustAsk && asked == null },
                "asked without need".takeIf { !q.mustAsk && asked != null },
                "opened ${phone.opened.size - before}".takeIf { phone.opened.size - before > q.maxOpened },
            )
            if (why.isEmpty()) pass++
            log.append("## ${q.id} ${if (why.isEmpty()) "PASS" else "FAIL $why"} | ${q.ask}\n  = ${r.speech}\n  end=${r.end} steps=${r.steps} modelMs=${r.modelMs} ms=$ms opened=${phone.opened.drop(before)} held=${r.held} confirm=${mailGate.confirmed} block=${mailGate.blocked} words=${mailGate.words} asked=$asked route=$route kind=$kind\n")
            log.append(steps.joinToString("\n")).append("\n\n")
            out.writeText(log.toString())
        }
        out.writeText("PASS $pass / ${qs.size}\n\n$log")
        assertTrue(qs.isNotEmpty())
    }
}

/** The same run without Gradle (a run of several minutes must not hold the build). */
fun main() = AskModelEvalTest().againstTheServer()
