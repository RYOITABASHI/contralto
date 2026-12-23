package dev.contralto.core.rules.phrases

/**
 * Japanese content cues for split-screen commands that name no app. A cue says which KIND of app the command is about.
 */
object PaneCuesJa : PaneCues {
    enum class Kind { BROWSER, CLOCK, MAPS }

    val CUES: List<Pair<Regex, Kind>> = listOf(
        Regex("""ページ|サイト|URL|ユーアールエル|タブ|検索結果|リンク|ウェブ|記事""", RegexOption.IGNORE_CASE) to Kind.BROWSER,
        Regex("""アラーム|タイマー|ストップウォッチ|目覚まし|世界時計""") to Kind.CLOCK,
        Regex("""ナビ|経路|ルート|目的地|到着""") to Kind.MAPS,
    )

    override val cues get() = CUES
}
