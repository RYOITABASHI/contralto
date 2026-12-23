package dev.contralto.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Android compiles regexes with ICU, which is stricter than the JVM: a literal `}` / `]` / `{` that is not escaped
 * throws PatternSyntaxException at class init (ExceptionInInitializerError on the device; the JVM tests pass). Every
 * Regex / Pattern / toRegex string literal in core and app main sources must follow the strict rule: braces and
 * brackets that are not syntax are escaped, inside and outside character classes. Each pattern must also compile.
 */
class RegexPortabilityTest {
    private val roots = listOf(File("src/main"), File("../app/src/main"))

    private val rawLit = "\"\"\"(?s:.*?)\"\"\""
    /** Group 1: one raw literal, or several joined with `+` (comment lines between them allowed). */
    private val raw = Regex("(?:Regex|Pattern\\.compile)\\(\\s*($rawLit(?:\\s*\\+(?:\\s*//[^\\n]*)*\\s*$rawLit)*)|($rawLit)\\.toRegex\\(")
    private val rawPiece = Regex(rawLit)
    private val lit = "\"(?:[^\"\\\\\\n]|\\\\.)*\""
    /** Group 1: one literal or several joined with `+` (each may be on its own line). */
    private val plain = Regex("(?:Regex|Pattern\\.compile)\\(\\s*($lit(?:\\s*\\+\\s*$lit)*)(?!\\s*\\+)|($lit)\\.toRegex\\(")
    private val piece = Regex(lit)

    /** Kotlin string templates become a plain letter (their value is checked where it is a literal itself). */
    private fun untemplate(s: String) = s.replace(Regex("(?<!\\\\)\\$\\{[^}]*\\}"), "X").replace(Regex("(?<!\\\\)\\$(?=[A-Za-z_])[A-Za-z_]\\w*"), "X")

    private fun unescape(s: String): String {
        val b = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) {
                    'n' -> b.append('\n'); 't' -> b.append('\t'); 'r' -> b.append('\r'); 'b' -> b.append('\b')
                    'u' -> { b.append(s.substring(i + 2, i + 6).toInt(16).toChar()); i += 4 }
                    else -> b.append(n)
                }
                i += 2
            } else { b.append(c); i++ }
        }
        return b.toString()
    }

    /** Null when the pattern follows the strict rule, else why not. */
    fun problem(p: String): String? {
        var i = 0
        var depth = 0 // character class nesting
        var classStart = -1
        while (i < p.length) {
            val c = p[i]
            when {
                c == '\\' -> { i += 2; continue }
                depth > 0 && c == '[' && !(p.startsWith("[:", i)) -> return "unescaped '[' inside a character class at $i"
                depth > 0 && c == ']' -> { if (i == classStart) return "']' first in a class at $i"; depth--; if (depth > 0) classStart = -1 }
                depth > 0 && (c == '{' || c == '}') -> return "unescaped '$c' inside a character class at $i"
                c == '[' -> { depth++; classStart = if (p.startsWith("[^", i)) i + 2 else i + 1; if (p.startsWith("[^", i)) i++ }
                c == ']' -> return "unescaped ']' outside a character class at $i"
                c == '{' -> {
                    val q = Regex("\\{\\d+(?:,\\d*)?\\}").matchAt(p, i) ?: return "unescaped '{' that is not a quantifier at $i"
                    if (i == 0 || p[i - 1] == '(' || p[i - 1] == '|') return "quantifier with nothing to repeat at $i"
                    i += q.value.length; continue
                }
                c == '}' -> return "unescaped '}' at $i"
            }
            i++
        }
        return if (depth != 0) "unclosed character class" else null
    }

    private fun patterns(): List<Pair<String, String>> = roots.flatMap { r ->
        assertTrue(r.isDirectory, "missing ${r.absolutePath}")
        r.walk().filter { it.extension == "kt" || it.extension == "java" }.flatMap { f ->
            val text = f.readText()
            val where = { at: Int -> "${f.path}:${text.substring(0, at).count { it == '\n' } + 1}" }
            raw.findAll(text).map { m ->
                val joined = rawPiece.findAll(m.groupValues[1].ifEmpty { m.groupValues[2] }).joinToString("") { it.value.substring(3, it.value.length - 3) }
                where(m.range.first) to untemplate(joined)
            } +
                plain.findAll(text).map { m ->
                val joined = piece.findAll(m.groupValues[1].ifEmpty { m.groupValues[2] }).joinToString("") { it.value.substring(1, it.value.length - 1) }
                where(m.range.first) to unescape(untemplate(joined))
            }
        }.toList()
    }

    @Test fun everyRegexLiteralIsPortableToIcu() {
        val all = patterns()
        assertTrue(all.size > 200, "found only ${all.size} regex literals; the scanner is broken")
        val bad = all.mapNotNull { (where, p) ->
            (runCatching { Regex(p) }.exceptionOrNull()?.let { "does not compile: ${it.message?.lines()?.first()}" } ?: problem(p))
                ?.let { "$where  $it  /$p/" }
        }
        assertEquals(emptyList(), bad)
    }

    @Test fun theRuleCatchesWhatIcuRejects() {
        assertTrue(problem("""\{[^}\n]*}""") != null)
        assertTrue(problem("""\[(\d+)]""") != null)
        assertTrue(problem("""[^,{}\n"]""") != null)
        assertEquals(null, problem("""("(?:id|node_id)"\s*:\s*)\[(\d+)\]\*?(?:[^,\{\}\n"]|\{[^\}\n]*\}|,(?=\d))*"""))
        assertEquals(null, problem("""a{2,3}b{1}c{4,}"""))
        assertTrue(problem("""x{y}""") != null)
        assertEquals(null, problem("""(?<![はて])(?:オン|オフ)$"""))
        assertEquals(null, problem("""(?<!\bnot\s)(?:on|off)$"""))
        assertTrue(problem("""(?<![}])x""") != null)
    }

    @Test fun concatenatedRawLiteralsAreReadWhole() {
        val joined = patterns().filter { it.first.contains("StatusPhrasesJa") }.map { it.second }
        assertTrue(joined.any { it.contains("を(?:オン|オフ|上げ|下げ|切|消)") && it.startsWith("(?:に|を)") }, joined.toString())
    }
}
