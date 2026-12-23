package dev.contralto.core.rules.phrases

import dev.contralto.core.i18n.Lang
import dev.contralto.core.rules.phrases.PaneCuesJa.Kind

/** Content cues (which kind of app a split-screen command is about), per language. */
interface PaneCues {
    val cues: List<Pair<Regex, Kind>>

    companion object {
        fun of(lang: Lang): PaneCues = when (lang) {
            Lang.JA -> PaneCuesJa
            Lang.EN -> PaneCuesEn
            Lang.ZH -> PaneCuesZh
        }
    }
}

object PaneCuesEn : PaneCues {
    private val I = RegexOption.IGNORE_CASE
    override val cues = listOf(
        Regex("""\b(?:page|site|website|url|tab|search\s+results?|link|web|article)s?\b""", I) to Kind.BROWSER,
        Regex("""\b(?:alarm|timer|stopwatch|world\s+clock)s?\b""", I) to Kind.CLOCK,
        Regex("""\b(?:navigation|navigate|directions|route|destination|arrival|eta)\b""", I) to Kind.MAPS,
    )
}

object PaneCuesZh : PaneCues {
    override val cues = listOf(
        Regex("""网页|网站|网址|URL|标签页|搜索结果|链接|文章""", RegexOption.IGNORE_CASE) to Kind.BROWSER,
        Regex("""闹钟|计时器|秒表|世界时钟""") to Kind.CLOCK,
        Regex("""导航|路线|目的地|到达""") to Kind.MAPS,
    )
}
