package dev.contralto.core.ask

import dev.contralto.core.rules.CommandText

/**
 * Forgiving, deterministic search over list rows: synonyms (MTG / ミーティング / 打ち合わせ / meeting), names by reading
 * (斉藤 / 齋藤 / さいとう / Saito) and foreign names across scripts (ブルーフィヨルド / Blue Fjord). No model.
 */
object AskText {
    private val DROP = Regex("[\\s\\-・‐－_'’.]")

    fun norm(s: String?): String = DROP.replace(CommandText.nfkc(s.orEmpty()).lowercase(), "")

    fun grams(t: String): Set<String> = if (t.length < 2) setOf(t) else (0 until t.length - 1).mapTo(HashSet()) { t.substring(it, it + 2) }

    /** General office and daily-life words; a line is one meaning in Japanese, English and Chinese. */
    private val SYNONYMS: List<List<String>> = """
        mtg ミーティング 打ち合わせ 打合せ 打合わせ うちあわせ 会議 商談 面談 meeting sync call 定例 電話会議 会议
        予約 booking reservation appointment 预约
        食事 ごはん ご飯 ランチ ディナー 会食 lunch dinner meal
        請求書 請求 invoice bill 发票 账单
        支払 支払い payment
        見学 視察 tour visit 訪問
        研修 講習 トレーニング training
        セミナー ウェビナー 講演 講座 勉強会 seminar webinar talk lecture
        メンテナンス メンテ 点検 保守 maintenance inspection
        締め切り 締切 期限 しめきり deadline due 截止
        飛行機 フライト 航空 flight 航班
        ホテル 宿泊 宿 hotel stay 酒店
        歯医者 歯科 dentist dental
        病院 クリニック 医院 診察 検診 健診 健康診断 doctor clinic checkup
        飲み会 忘年会 新年会 懇親会 歓迎会 送別会 party
        契約 contract agreement 合同
        見積 見積書 見積もり quote estimate 报价
        資料 書類 document documents
        納品 配達 配送 お届け 荷物 delivery shipment parcel 快递
        引っ越し 引越し 移転 move moving
        面接 interview
        旅行 出張 trip travel
        練習 practice
        試合 大会 match game
        工事 施工 construction
        発表会 コンサート 演奏会 recital concert
        美容院 美容室 ヘアサロン カット salon haircut
    """.trim().lines().map { l -> l.trim().split(' ').map(::norm) }

    /** Words that carry no search meaning: mail / calendar / question words and particles. */
    private val STOP: Set<String> = ("メール めーる mail mails email emails inbox 受信箱 件 内容 日時 日程 予定 スケジュール カレンダー calendar schedule event events いつ 何時 何日 何曜日 " +
        "どこ 誰 だれ 何 なに いくら 教えて 調べて 確認して 見て 読んで について 場所 会場 時間 開始 終了 日 次 次回 今度 一番 最新 最近 金額 " +
        "ある ない あります 入ってる ですか は を に が の と で から まで へ も って 私 僕 俺 " +
        "the a an of to for from with about my me i we us our is are was were do does did have has had at on in and or it its be will when where who what which how much many time date place next latest last new say says said tell show check please there any get got " +
        "邮件 日历 什么时候 哪里 在哪 几点 谁 多少 我 我的 的 了 吗 是 在 和 跟 有").split(' ').map(::norm).toSet()

    /** Question endings and date words: never part of what is searched for. */
    private val QUESTION = Regex(
        "(?:は|って|が|の|、)*(?:いつ|何時|何日|何曜日?|どこ|だれ|誰|いくら|何て|なんて|何|なに)(?:から|まで|に|で|と|の)*(?:ですか|でしたか|でしたっけ|でしょうか|だっけ|だった|なの|になった|になってる|書いてある|書いてた|書いてあった|言ってる|言ってた|かな|か)?(?=$|[\\s、。？?!！]|[一-龥])" +
            "|(?:教えて|調べて|確認して|読んで|見て)(?:ください|くれる|もらえる|ほしい)?|(?:来|き|届い|とどい|入っ|あっ)(?:てる|ている|てた|ていた|てます|てますか|ています|た|たっけ)(?=$|[\\s、。？?])|(?:あります|ある)か?(?=$|[\\s、。？?])",
    )
    private val DATES = Regex(
        "(?:(?:\\d{4}年)?\\d{1,2}月(?:\\d{1,2}日)?|\\d{1,2}/\\d{1,2}|\\d{1,2}日|(?:再来|来|今|先)(?:週|月)末?|今日|本日|明日|明後日|昨日|あした|あさって|きのう|おととい|[月火水木金土日]曜日?" +
            "|(?i:\\b(?:today|tomorrow|yesterday|tonight|weekend|week|month|(?:mon|tues|wednes|thurs|fri|satur|sun)day)\\b)|今天|明天|后天|昨天|[下上这本]周[一二三四五六日天]?)の?",
    )
    private val BREAK = Regex(
        "[\\s、,，。.?？!！・/「」()（）:：]+|(?<=[一-龥ァ-ヶー])(?:からの|から|まで|より|について|に関する|との|の|と|は|が|を|に|で)|(?<=[ぁ-ん])の(?=[一-龥ァ-ヶA-Za-z])" +
            "|(?<=さん|さま)(?:からの|から|との|への|へ|に|の|と|は|が)|['’]s\\b",
    )
    private val HONORIFIC = Regex("(?:さん|様|さま|くん|君|ちゃん|先生)$")
    private val TAIL = Regex("(?<=[ぁ-ん])(?:との|から|って|は|が|を|に|の|で|と)$")

    /** Content words of a query or a question. Honorifics, particles, question, date and mail words are left out. */
    fun words(q: String?): List<String> {
        val out = LinkedHashSet<String>()
        val t = DATES.replace(QUESTION.replace(CommandText.nfkc(q.orEmpty()), " "), " ")
        for (p in BREAK.split(t)) {
            var w = norm(HONORIFIC.replace(p, ""))
            if (w !in STOP && !known(w)) w = norm(HONORIFIC.replace(TAIL.replace(w, ""), ""))
            if (w.isNotEmpty() && w !in STOP && !w.all { it.isDigit() } && !(w.length == 1 && w[0].code < 0x3400)) out += w
        }
        return out.toList()
    }

    private fun known(w: String) = SYNONYMS.any { w in it }

    fun synonyms(w: String): List<String> = SYNONYMS.filter { g -> w in g }.flatten().filter { it != w }.distinct()

    /** The words of a synonym group that occur in [w] (「定例会議」 holds 定例 and 会議). */
    private fun inGroup(g: List<String>, w: String) = g.filter { (it.length >= 2) && if (it[0].code < 128) it == w else it in w }

    private fun occurs(x: String, text: String) = x in text

    /** 1 = the word is there; 0.9 = a synonym is; else up to 0.8 for most of its character pairs (a typo, an ending). */
    fun wordScore(w: String, text: String): Double {
        if (w.isEmpty()) return 0.0
        if (occurs(w, text)) return if (w.length == 1) 0.5 else 1.0 // 「林」 is also in 「小林」
        for (g in SYNONYMS) {
            val hit = inGroup(g, w)
            if (hit.isEmpty() || g.none { occurs(it, text) }) continue
            var rest = w
            for (x in hit.sortedByDescending { it.length }) rest = rest.replaceFirst(x, "")
            return if (rest.length < 2) 0.9 else 0.45 + 0.45 * wordScore(rest, text)
        }
        if (w.length < 3) return 0.0
        val g = grams(w)
        val s = g.count { it in text }.toDouble() / g.size
        return if (s >= 0.5) 0.8 * s else 0.0
    }

    /** Like [wordScore] for people and companies: the same reading or the same sound in another script counts too. */
    fun nameScore(w: String, names: String): Double {
        val t = norm(names)
        if (w.isEmpty() || t.isEmpty()) return 0.0
        val whole = w.length > 1 || names.split(Regex("[\\s(（]+")).any { norm(it) == w }
        if (w in t && whole) return 1.0
        if (NameReadings.withoutWith(w)?.let { it in t } == true) return 0.9
        val a = NameReadings.readings(w)
        val b = NameReadings.readings(names)
        if (a.any { it in b }) return 0.9
        if (!whole) return 0.0
        val s = wordScore(w, t)
        if (s > 0) return s
        for (x in a) for (y in b) if (x.length >= 4 && y.length >= 4) {
            val gx = grams(x); val gy = grams(y)
            if (gx.count { it in gy }.toDouble() / maxOf(gx.size, gy.size) >= 0.6) return 0.6
        }
        return if (NameReadings.soundsLike(w, names)) 0.7 else 0.0
    }

    /** How well a row fits [words]: the mean over the words of the better of topic and name. */
    fun score(words: List<String>, names: String, text: String): Double {
        if (words.isEmpty()) return 1.0
        val body = norm("$names $text")
        return words.sumOf { maxOf(wordScore(it, body), nameScore(it, names)) } / words.size
    }

    private val REPLY = Regex("^(?:(?:re|fw|fwd|aw|返信|転送|回复|转发)\\s*(?:\\[\\d+\\])?\\s*[:：]\\s*)+", RegexOption.IGNORE_CASE)

    /** A subject without Re: / Fwd:, the key of a thread across rows. */
    fun thread(subject: String): String = norm(REPLY.replace(CommandText.nfkc(subject), ""))
}

/**
 * Readings of Japanese names without a dictionary on the phone: a table of common surnames whose spellings the speech
 * recognizer mixes up, kana as they are, and a consonant skeleton to compare katakana with Latin spellings. A name that
 * is not in the table matches only by its characters.
 */
object NameReadings {
    private val TABLE: Map<String, List<String>> = """
        さいとう 斉藤 斎藤 齋藤 齊藤 西藤|わたなべ 渡辺 渡邊 渡邉 渡部|わたべ 渡部|あべ 阿部 安部 安倍 阿倍|いとう 伊藤 伊東 井藤|おおた 太田 大田|さかもと 坂本 阪本 坂元
        かわい 川井 河合 川合 河井|あいだ 相田 会田 合田|たかはし 高橋 髙橋 高梁|はやし 林|こばやし 小林|やまざき 山崎 山﨑|やまさき 山崎 山﨑|なかじま 中島 中嶋 中嶌|なかしま 中島 中嶋
        しまだ 島田 嶋田|すずき 鈴木 鈴樹|さとう 佐藤 左藤|たなか 田中|やまもと 山本 山元|なかむら 中村 仲村|かとう 加藤 加東|よしだ 吉田|やまだ 山田|ささき 佐々木 佐佐木|まつもと 松本 松元
        いのうえ 井上|きむら 木村|しみず 清水 志水|もり 森 毛利|いけだ 池田|はしもと 橋本 橋元|いしかわ 石川|おがわ 小川|まえだ 前田|ふじた 藤田|ごとう 後藤 五藤|おかだ 岡田|はせがわ 長谷川
        むらかみ 村上|こんどう 近藤|いしい 石井|さかい 酒井 坂井 堺|えんどう 遠藤|あおき 青木|ふじい 藤井|にしむら 西村|ふくだ 福田|みうら 三浦|ふじわら 藤原|おかもと 岡本|まつだ 松田|なかがわ 中川
        なかの 中野|はらだ 原田|おの 小野|たむら 田村|たけうち 竹内 武内|かねこ 金子|わだ 和田|なかやま 中山 仲山|いしだ 石田|うえだ 上田 植田|もりた 森田|はら 原|しばた 柴田 芝田|みやざき 宮崎 宮﨑
        みやもと 宮本|うちだ 内田|たかぎ 高木 髙木|あんどう 安藤 安東|たにぐち 谷口|おおの 大野|まるやま 丸山 円山|いまい 今井|こうの 河野 高野|かわの 河野 川野|たかの 高野|ふじもと 藤本|むらた 村田
        たけだ 武田 竹田|うえの 上野|すぎやま 杉山|ますだ 増田 益田|すがわら 菅原|ひらの 平野|こじま 小島 児島 小嶋|おじま 小島|くぼ 久保|ちば 千葉|まつい 松井|のぐち 野口|いわさき 岩崎|まつお 松尾
        きのした 木下|さの 佐野|のむら 野村|きくち 菊地 菊池|すぎもと 杉本|あらい 新井 荒井|ふるかわ 古川|はまだ 浜田 濱田|いちかわ 市川|こまつ 小松|たかだ 高田|みずの 水野|よしかわ 吉川|やまうち 山内
        にしだ 西田|きたむら 北村 喜多村|にしかわ 西川|ほんだ 本田 本多|くぼた 久保田 窪田|いわた 岩田|つちや 土屋|かわかみ 川上 河上|ほり 堀|なかた 中田 仲田|なかだ 中田|あきやま 秋山|よしむら 吉村 芳村
        かわさき 川崎 河崎|みなみ 南|おおしま 大島 大嶋|おかざき 岡崎|ひらた 平田|やぎ 八木|いがらし 五十嵐|はっとり 服部|まつおか 松岡|しのはら 篠原|くろだ 黒田|おぜき 小関 尾関|かさい 笠井 葛西 河西
        おおつか 大塚|もちづき 望月|つじ 辻|にしおか 西岡|くまがい 熊谷|くどう 工藤|よこやま 横山|みやた 宮田|たしろ 田代|おざわ 小沢 小澤|くろさわ 黒沢 黒澤|たきざわ 滝沢 滝澤|みずたに 水谷|ほそかわ 細川|ほしの 星野
        ほった 堀田|やすだ 安田 保田|なかにし 中西|ひぐち 樋口|おおにし 大西|せきぐち 関口|かまた 鎌田|ふじさき 藤崎|くりはら 栗原|しらいし 白石|えぐち 江口|はやかわ 早川|くわはら 桑原|うえはら 上原|かがわ 香川|たちばな 橘 立花
    """.trim().split('|', '\n').filter { it.isNotBlank() }.map { it.trim().split(' ') }.groupBy({ it[0] }, { it.drop(1) }).mapValues { it.value.flatten() }

    private val BY_KANJI: List<Pair<String, String>> = TABLE.flatMap { (r, ks) -> ks.map { it to r } }.sortedByDescending { it.first.length }
    private val SPACES = Regex("[\\s、,，()（）<>・/]+")

    private fun hira(s: String) = buildString { for (c in s) append(if (c in 'ァ'..'ヶ') c - 0x60 else c) }
    private fun kana(s: String) = s.isNotEmpty() && s.all { it in 'ぁ'..'ゖ' || it in 'ァ'..'ヶ' || it == 'ー' }
    private fun latin(s: String) = s.isNotEmpty() && s.all { it in 'a'..'z' }

    /** Other spellings of the surname [w] (same reading), for an app whose own search matches characters only. */
    /** Chinese "with" sticks to the name in front of it (和王芳): the name alone, for words long enough to hold both. */
    fun withoutWith(w: String): String? = w.drop(1).takeIf { it.length >= 2 && w[0] in "和跟与與" && it.all { c -> c in '\u4e00'..'\u9fff' } }

    fun spellings(w: String): List<String> {
        val rs = when {
            kana(w) -> listOf(hira(w))
            latin(w) -> TABLE.keys.filter { romaji(it) == short(w) }
            else -> BY_KANJI.filter { it.first == w }.map { it.second }
        }
        return (rs.flatMap { TABLE[it].orEmpty() } + listOfNotNull(withoutWith(w))).filter { it != w }.distinct()
    }

    /** Hiragana readings and romaji of the names in [text]. */
    fun readings(text: String): Set<String> {
        val out = HashSet<String>()
        for (part in text.split(SPACES)) {
            val p = AskText.norm(part)
            if (p.isEmpty()) continue
            val hits = BY_KANJI.filter { p.startsWith(it.first) }
            val longest = hits.maxOfOrNull { it.first.length } ?: 0
            // 「林田」 is not 「林」: a one-character surname counts only when it is the whole word.
            hits.filter { it.first.length == longest && (longest > 1 || p.length == 1) }.forEach { out += it.second; out += romaji(it.second) }
            if (p.length >= 2 && kana(p)) { out += hira(p); out += romaji(hira(p)) }
            if (p.length >= 3 && latin(p)) out += short(p)
        }
        return out
    }

    private val SYLLABLES: Map<Char, String> = ("あa いi うu えe おo かka きki くku けke こko さsa しshi すsu せse そso たta ちchi つtsu てte とto なna にni ぬnu ねne のno はha ひhi ふfu へhe ほho まma みmi むmu めme もmo やya ゆyu よyo " +
        "らra りri るru れre ろro わwa をo んn がga ぎgi ぐgu げge ごgo ざza じji ずzu ぜze ぞzo だda ぢji づzu でde どdo ばba びbi ぶbu べbe ぼbo ぱpa ぴpi ぷpu ぺpe ぽpo ゔvu ぁa ぃi ぅu ぇe ぉo").split(' ')
        .associate { it[0] to it.drop(1) }

    /** Hepburn without long vowels (さいとう → saito). */
    fun romaji(hira: String): String {
        val b = StringBuilder()
        for (c in hira) when (c) {
            'ゃ', 'ゅ', 'ょ' -> {
                val v = when (c) { 'ゃ' -> "a"; 'ゅ' -> "u"; else -> "o" }
                if (b.isNotEmpty() && b.last() == 'i') b.deleteCharAt(b.length - 1)
                b.append(if (b.endsWith("sh") || b.endsWith("ch") || b.endsWith("j")) v else "y$v")
            }
            'ぁ', 'ぃ', 'ぅ', 'ぇ', 'ぉ' -> { if (b.isNotEmpty() && b.last() in "aiueo") b.deleteCharAt(b.length - 1); b.append(SYLLABLES[c]) }
            else -> b.append(SYLLABLES[c] ?: "")
        }
        return short(b.toString())
    }

    private fun short(s: String) = AskText.norm(s).replace("ou", "o").replace("oo", "o").replace("oh", "o").replace("uu", "u")

    /** Consonants only, with the sounds Japanese does not tell apart made equal (l / r, v / b, f / ph, j / y). */
    private fun skeleton(s: String): String {
        val n = AskText.norm(s)
        val l = if (latin(n)) n else if (kana(n)) romaji(hira(n)) else return ""
        val t = l.replace("ph", "f").replace("th", "s").replace("sh", "s").replace("ch", "t").replace("ts", "t").replace("ck", "k").replace('c', 'k').replace('q', 'k')
            .replace("x", "ks").replace('l', 'r').replace('v', 'b').replace('y', 'j').replace('z', 's').filter { it !in "aiueoh" }
        val b = StringBuilder()
        for (c in t) if (b.isEmpty() || b.last() != c) b.append(c)
        return b.toString()
    }

    /** ブルーフィヨルド ~ Blue Fjord: the same consonants in the same order across scripts. */
    fun soundsLike(w: String, names: String): Boolean {
        val a = skeleton(w)
        if (a.length < 3) return false
        val latinW = latin(AskText.norm(w))
        val parts = names.split(SPACES).filter { it.isNotBlank() }
        val joined = parts.indices.flatMap { i -> (i + 1..minOf(parts.size, i + 3)).map { parts.subList(i, it).joinToString("") } }
        return joined.any { p -> latin(AskText.norm(p)) != latinW && skeleton(p).let { it == a || (a.length >= 5 && it.length >= 5 && near(it, a)) } }
    }

    private fun near(x: String, y: String): Boolean {
        val g = AskText.grams(x); val h = AskText.grams(y)
        return g.count { it in h }.toDouble() / maxOf(g.size, h.size) >= 0.75
    }
}
