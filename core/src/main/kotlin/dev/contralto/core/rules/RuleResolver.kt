package dev.contralto.core.rules

import dev.contralto.core.Action
import dev.contralto.core.AppEntry
import dev.contralto.core.Resolution
import dev.contralto.core.Resolver
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.Tier
import dev.contralto.core.i18n.Lang
import dev.contralto.core.i18n.LangDetect

/**
 * Tier 0: deterministic resolver, no model.
 *
 * Handles launch / tap-by-text / back / home / scroll / type; everything else (questions,
 * multi-step requests, ambiguous targets) becomes [Resolution.NeedsBrain] with a short hint.
 */
class RuleResolver(
    /** The language of a command (setting + script, [LangDetect.decide]); Japanese unless wired otherwise. */
    private val langOf: (String) -> Lang = LangDetect.fixed(Lang.JA),
) : Resolver {

    override fun resolve(command: String, screen: ScreenSnapshot, apps: List<AppEntry>): Resolution {
        val lang = langOf(command)
        return when (val intent = IntentParser.parse(command, lang)) {
            is Intent.Back -> done(Action.Back, "back")
            is Intent.Home -> done(Action.Home, "home")
            is Intent.Scroll -> done(Action.Scroll(intent.direction), "scroll ${intent.direction}")
            is Intent.Launch -> launch(intent.target, apps) { NeedsBrainOf("launch", intent.target, it) }
            is Intent.Open -> launch(intent.target, apps) { reason ->
                // Not an app: maybe an on-screen item ("Wi-Fiを開いて").
                if (screen.secure) return@launch NeedsBrainOf("open", intent.target, reason)
                when (val r = NodeMatcher(screen).find(intent.target)) {
                    is NodeMatcher.Result.Match -> done(Action.ClickNode(r.node.id), "open on screen: ${r.explanation}")
                    is NodeMatcher.Result.Ambiguous -> NeedsBrainOf("open", intent.target, "ambiguous on screen (${r.candidates.size})")
                    is NodeMatcher.Result.Unusable -> NeedsBrainOf("open", intent.target, "$reason; on screen only zero-area/off-screen (${r.count})")
                    // Only a plain "no such app" may be an off-screen item worth scrolling for (not an ambiguous app).
                    NodeMatcher.Result.NoMatch -> NeedsBrainOf("open", intent.target, reason,
                        if (reason == NO_APP && !looksMultiStep(intent.target, apps, lang)) missFlags(screen) else emptyList())
                }
            }
            is Intent.Tap -> tap(intent.target, screen)
            is Intent.Type -> type(intent, screen)
            is Intent.OpenUrl -> openUrl(intent, apps)
            is Intent.Unknown -> Resolution.NeedsBrain("intent=unknown reason=${intent.reason}")
        }
    }

    private inline fun launch(target: String, apps: List<AppEntry>, onFail: (String) -> Resolution): Resolution =
        when (val r = AppMatcher.match(target, apps)) {
            is AppMatcher.Result.Match ->
                done(Action.LaunchApp(r.app.packageName), "launch ${r.app.label} (${r.explanation})")
            is AppMatcher.Result.Ambiguous ->
                onFail("ambiguous app: " + r.candidates.joinToString(",") { it.label })
            AppMatcher.Result.NoMatch -> onFail(NO_APP)
        }

    /**
     * "Chromeでexample.comを開いて" → one VIEW intent (no typing, no model). The browser named before で must be one
     * installed app; an unknown or ambiguous name is left to the brain. Without a name the default browser opens it.
     */
    private fun openUrl(intent: Intent.OpenUrl, apps: List<AppEntry>): Resolution {
        val pkg = intent.app?.let { name ->
            when (val r = AppMatcher.match(name, apps)) {
                is AppMatcher.Result.Match -> r.app.packageName
                else -> return NeedsBrainOf("open_url", intent.url, "app '$name' not unique")
            }
        }
        return done(Action.OpenUrl(normalizeUrl(intent.url), pkg), "open url${pkg?.let { " in $it" } ?: ""}")
    }

    private fun tap(target: String, screen: ScreenSnapshot): Resolution {
        if (screen.secure) return NeedsBrainOf("tap", target, "secure screen")
        return when (val r = NodeMatcher(screen).find(target)) {
            is NodeMatcher.Result.Match -> done(Action.ClickNode(r.node.id), "tap: ${r.explanation}")
            is NodeMatcher.Result.Ambiguous ->
                NeedsBrainOf("tap", target, "ambiguous (${r.candidates.size}): ids=" + r.candidates.take(5).joinToString(",") { it.id.toString() })
            is NodeMatcher.Result.Unusable -> NeedsBrainOf("tap", target, "only zero-area/off-screen matches (${r.count})")
            NodeMatcher.Result.NoMatch -> NeedsBrainOf("tap", target, "no node match", missFlags(screen))
        }
    }

    private fun type(intent: Intent.Type, screen: ScreenSnapshot): Resolution {
        if (screen.secure) return NeedsBrainOf("type", intent.text, "secure screen")
        val editable = screen.nodes.filter { it.editable && it.visibleToUser && it.enabled }
        if (intent.field != null) {
            val f = matchKey(intent.field.replace(Regex("(?:欄|ボックス|フィールド|バー)$"), ""))
            val named = editable.filter { n ->
                listOf(n.hintText, n.contentDescription, n.text, n.resourceId?.substringAfterLast('/'))
                    .any { v -> v != null && f.isNotEmpty() && matchKey(v).contains(f) }
            }
            if (named.size == 1) return done(Action.TypeText(named[0].id, intent.text), "type into '${intent.field}' (node ${named[0].id})")
        }
        return when (editable.size) {
            0 -> NeedsBrainOf("type", intent.text, "no editable field", listOf(ResolverHints.SCREEN_MISS))
            1 -> done(Action.TypeText(editable[0].id, intent.text), "type into the only editable field (node ${editable[0].id})")
            // Several fields: type into whichever one has input focus.
            else -> done(Action.TypeText(null, intent.text), "type into the focused field")
        }
    }

    /**
     * "Chromeでexample.comを開いて" parses as Open("Chromeでexample.com"); it is a multi-step request for
     * the brain, not an off-screen item, so it must not trigger re-snapshots or scrolling.
     */
    private fun looksMultiStep(target: String, apps: List<AppEntry>, lang: Lang): Boolean {
        if (URL_LIKE.containsMatchIn(target)) return true
        if (lang == Lang.EN) {
            // "Display in Settings"
            val m = IN_APP_EN.matchEntire(target) ?: return false
            return AppMatcher.match(m.groupValues[2], apps) is AppMatcher.Result.Match
        }
        if (lang == Lang.ZH) {
            // 「设置里的显示」
            val m = IN_APP_ZH.matchEntire(target) ?: return false
            return AppMatcher.match(m.groupValues[1], apps) is AppMatcher.Result.Match
        }
        val m = IN_APP.matchEntire(target) ?: return false
        return AppMatcher.match(m.groupValues[1], apps) is AppMatcher.Result.Match
    }

    companion object {
        /**
         * "設定でディスプレイを開いて" / "Chromeでexample.comを開いて": the app named before で, if it is one installed
         * app (unique match). The orchestrator launches it before asking the brain, so the brain starts in the
         * right app instead of hunting for it on the home screen. Null when there is no such prefix.
         */
        fun leadingApp(command: String, apps: List<AppEntry>, lang: Lang = Lang.JA): AppEntry? {
            val c = CommandText.clean(command, lang)
            fun app(m: MatchResult?): AppEntry? {
                val name = m?.groupValues?.get(1)?.trim() ?: return null
                if (name.isEmpty() || name.length > 20) return null
                return (AppMatcher.match(name, apps) as? AppMatcher.Result.Match)?.app
            }
            if (lang == Lang.EN) return LEAD_APP_EN.firstNotNullOfOrNull { app(it.find(c)) }
            if (lang == Lang.ZH) return LEAD_APP_ZH.firstNotNullOfOrNull { app(it.find(c)) }
            return app(LEAD_APP.find(c))
        }

        private val LEAD_APP = Regex("^(.+?)(?:アプリ)?(?:で|を開いて、|を開いて|開いて、)(?=.)")
        /** "in Maps, search for Tokyo station", "open Chrome and …", "search for cats on YouTube". */
        private val LEAD_APP_EN = listOf(
            Regex("^(?:in|on|using|with)\\s+(?:the\\s+)?(.{1,20}?)(?:\\s+app)?\\s*,\\s*(?=\\S)", RegexOption.IGNORE_CASE),
            Regex("^(?:open|launch)\\s+(?:the\\s+)?(.{1,20}?)(?:\\s+app)?\\s*,?\\s+(?:and|then)\\s+(?=\\S)", RegexOption.IGNORE_CASE),
            Regex("^(?:in|on|using)\\s+(?:the\\s+)?(\\S{1,20})(?:\\s+app)?\\s+(?=\\S)", RegexOption.IGNORE_CASE),
            Regex("^.*\\S\\s+(?:in|on|using|with)\\s+(?:the\\s+)?(.{1,20}?)(?:\\s+app)?$", RegexOption.IGNORE_CASE),
        )
        /** 「在地图里搜索东京站」「用微信，给妈妈发消息」「打开Chrome然后…」. */
        private val LEAD_APP_ZH = listOf(
            Regex("^(?:在|用)\\s*(.{1,20}?)(?:应用)?(?:(?:里面|里|中|上)\\s*[，,]?|\\s*[，,])\\s*(?=\\S)", RegexOption.IGNORE_CASE),
            Regex("^(?:打开|启动)\\s*(.{1,20}?)(?:应用)?\\s*[，,]?\\s*(?:然后|再|并且?|接着)(?=\\S)", RegexOption.IGNORE_CASE),
            Regex("^(?:打开|启动)\\s*(.{1,20}?)(?:应用)?\\s*[，,]\\s*(?=\\S)", RegexOption.IGNORE_CASE),
        )
        private val IN_APP_ZH = Regex("^(.+?)(?:里面的|里的|中的|里|的)(.+)$")
        private val IN_APP_EN = Regex("^(.+?)\\s+(?:in|on|from|using)\\s+(?:the\\s+)?(.+?)(?:\\s+app)?$", RegexOption.IGNORE_CASE)
        private const val NO_APP = "no app match"

        /** Spoken "example.com" → "https://example.com"; an explicit http(s) scheme is kept. */
        fun normalizeUrl(spoken: String): String {
            val u = spoken.trim()
            return if (Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(u)) u else "https://$u"
        }
        private val URL_LIKE = Regex("[A-Za-z0-9-]+\\.[A-Za-z]{2,}")
        private val IN_APP = Regex("^(.+?)(?:で|から)(.+)$")
    }

    private fun done(a: Action, why: String): Resolution = Resolution.Resolved(listOf(a), Tier.RULES, why)

    /** Target absent from this snapshot: the orchestrator may re-snapshot or scroll and retry. */
    private fun missFlags(screen: ScreenSnapshot): List<String> =
        if (ResolverHints.hasScrollable(screen)) listOf(ResolverHints.SCREEN_MISS, ResolverHints.SCROLLABLE)
        else listOf(ResolverHints.SCREEN_MISS)

    @Suppress("FunctionName")
    private fun NeedsBrainOf(intent: String, target: String, reason: String, flags: List<String> = emptyList()): Resolution =
        Resolution.NeedsBrain(ResolverHints.withFlags("intent=$intent target=$target reason=$reason", flags))

}
