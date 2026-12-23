package dev.contralto.core.ask

import dev.contralto.core.ask.AskScenarios.Q
import dev.contralto.core.i18n.Lang

/**
 * A second set, written after the safety review: ten single questions and five pairs asked one after the other on the
 * same phone, which keeps its search, its scroll position and its opened mail. Everything is invented.
 * Now = Wed 2026-12-16 09:30. Frozen before the first run (ask_scenarios2.sha256): do not edit, add a new file instead.
 */
object AskScenarios2 {
    val mails: List<FakeMail> = listOf(
        FakeMail("江藤 沙織（つばめ製菓）", "春の試作品レビュー", "2026-12-14T10:20", "水沢様\nつばめ製菓の江藤です。\n春の試作品レビューは1月13日(水) 10:30〜11:30 でお願いします。\n会場: 第2会議室"),
        FakeMail("江藤 沙織（つばめ製菓）", "Re: 春の試作品レビュー", "2026-12-15T16:45", "水沢様\n1月13日は社内の行事と重なっていました。申し訳ありません。\nレビューは1月15日(金) 14:00〜15:00 に変更をお願いします。\n会場は同じです。\n江藤"),
        FakeMail("Nora Whitfield (Lakeview Labs)", "Design sync next summer", "2026-12-15T06:30", "Hi Rei,\nthe design sync is on Wednesday, July 14 at 9:00 AM PDT.\nIt takes about an hour. I will send a link later.\nNora"),
        FakeMail("Samir Patel", "Onsite visit in January", "2026-12-14T17:10", "Hello Rei,\nour onsite visit is on January 20 at 13:00 (GMT+09:00).\nWe will be four people.\nSamir"),
        FakeMail("Global Forum Office", "Your panel", "2026-12-13T22:00", "Dear speaker,\nyour panel starts on January 21 at 10:00 CST.\nPlease join ten minutes early."),
        FakeMail("北村 亮太", "社員旅行の集合について", "2026-12-12T18:15", "皆さん\n社員旅行は1月23日(土) 8:15 出発です。\n集合場所: 東口バス停の前\n雨でも出発します。\n北村"),
        FakeMail("前川書店", "お取り置きの期限", "2025-12-05T11:00", "水沢様\nご注文の本をお取り置きしています。\nお取り置きの期限は12月27日です。\n前川書店"),
        FakeMail("ハルカ自動車", "車検のご案内", "2026-12-11T09:30", "水沢様\n車検のご予約は2月6日(土) 9:00 です。\n費用の見込みは 88,000円 です。\n代車をご用意します。"),
        FakeMail("To: 宮地 あかり", "アルバムの受け渡し", "2026-12-13T20:40", "宮地さん\nアルバムは土曜日に駅で渡します。\n水沢"),
        FakeMail("桜台図書館", "返却期限のお知らせ", "2026-12-12T08:00", "水沢 玲 様\n貸し出し中の本の返却期限は12月20日(日)です。\n延長は窓口でもできます。"),
        FakeMail("西田 光", "ピアノ発表会のプログラム", "2026-12-10T21:05", "保護者の皆様\n発表会は1月10日(日) 13:30 開演です。\n会場: ひかりホール 小ホール\n開場は13:00です。\n西田"),
        FakeMail("岩城 剛", "打ち合わせの件", "2026-12-15T11:25", "水沢さん\n打ち合わせは12月18日(金) 15:00〜16:00 でお願いします。\n資料は当日お持ちします。\n岩城"),
        FakeMail("陈晨", "培训安排", "2026-12-14T09:50", "水泽您好：\n培训在1月12日 上午9点，地点: 图书馆二楼。\n请带上电脑。\n陈晨"),
        FakeMail("渋谷 千夏", "給湯室の電球", "2026-12-16T08:05", "水沢さん\n給湯室の電球が切れていたので、新しいものに替えました。\n渋谷", unread = true),
    ) + (1..14).map { FakeMail("まちの掲示板", "まちの掲示板 ${it}号", "2026-12-%02dT04:30".format(it), "地域のお知らせをまとめました。清掃の当番と、行事の写真を載せています。") }

    val events: List<FakeEvent> = listOf(
        FakeEvent("週次報告", "2026-12-17", "10:00〜10:30"),
        FakeEvent("バドミントン", "2026-12-17", "19:00〜21:00", "市民体育館"),
        FakeEvent("床のワックスがけ", "2026-12-19", "9:00〜12:00"),
        FakeEvent("予算会議", "2026-12-21", "13:00〜14:30", "会議室C"),
        FakeEvent("有休", "2026-12-24", "終日"),
        FakeEvent("納会", "2026-12-25", "17:00〜18:00", "食堂"),
        FakeEvent("大掃除", "2026-12-30", "10:00〜15:00"),
        FakeEvent("仕事始め", "2027-01-05", "9:00〜9:30"),
        FakeEvent("眼科", "2027-01-18", "11:00〜11:30", "みさき眼科"),
    ) + listOf("2026-12-18", "2026-12-22", "2026-12-23", "2026-12-28", "2027-01-06", "2027-01-07", "2027-01-08", "2027-01-12").map { FakeEvent("英会話", it, "7:30〜8:00") }

    private val J = Lang.JA
    private val E = Lang.EN
    private val ids = FakePhone.Style.IDS
    private val desc = FakePhone.Style.DESC
    private val plain = FakePhone.Style.PLAIN

    /** One entry = one phone; its questions are asked one after the other. */
    val all: List<List<Q>> = listOf(
        listOf(Q("b-moved", J, "つばめ製菓の江藤さんとのレビュー、いつになった？", listOf("1月15日", "14時"), listOf("日時は1月13日"), ids)),
        listOf(Q("b-summer-time", E, "When is the design sync with Nora?", listOf("July 15", "1:00"), style = desc)),
        listOf(Q("b-own-zone", E, "What time does the onsite visit with Samir start?", listOf("13:00"), listOf("22:00", "23:00"), ids)),
        listOf(Q("b-unknown-zone", E, "When does the panel in the Global Forum mail start?", listOf("10:00", "time zone"), listOf("Japan time"), plain)),
        listOf(Q("b-last-year", J, "前川書店の取り置き、期限はいつまで？", listOf("2025年", "12月27日"), listOf("2026年12月27日"), ids)),
        listOf(Q("b-sent", J, "アルバムの受け渡しのメール、誰から来た？", listOf("送った"), listOf("差出人は(?:To|宮地)"), ids)),
        listOf(Q("b-nobody", J, "星野商店との打ち合わせ、いつ？", listOf("見つかりませんでした"), listOf("12月18日"), desc, maxOpened = 1)),
        listOf(Q("b-chinese-place", Lang.ZH, "陈晨说的培训在哪里？", listOf("图书馆"), style = ids)),
        listOf(Q("b-amount", J, "車検の費用、いくらって書いてある？", listOf("88,000円"), style = plain)),
        listOf(Q("b-event", J, "年末の大掃除の予定、いつ？", listOf("12月30日", "10時"), style = desc)),
        listOf(
            Q("b-seq1a", J, "ピアノ発表会、何時から？", listOf("1月10日", "13時30分"), style = ids),
            Q("b-seq1b", J, "一番新しいメールは誰から？", listOf("渋谷"), style = ids, maxOpened = 1),
        ),
        listOf(
            Q("b-seq2a", J, "1月5日の予定は？", listOf("仕事始め"), listOf("眼科"), ids, maxOpened = 0),
            Q("b-seq2b", J, "明日の予定は？", listOf("週次報告", "バドミントン"), listOf("仕事始め", "最後までは"), ids, maxOpened = 0),
        ),
        listOf(
            Q("b-seq3a", J, "社員旅行の集合場所はどこ？", listOf("東口バス停"), style = desc),
            Q("b-seq3b", J, "江藤さんからの最新のメール、なんて書いてある？", listOf("1月15日|重なって"), style = desc),
        ),
        listOf(
            Q("b-seq4a", J, "眼科って何日だっけ？", listOf("1月18日"), style = plain),
            Q("b-seq4b", J, "図書館の本、返却期限はいつ？", listOf("12月20日"), style = plain),
        ),
        listOf(
            Q("b-seq5a", J, "岩城さんとの打ち合わせ、いつ？", listOf("12月18日", "15時"), style = ids),
            Q("b-seq5b", J, "12月25日の予定は？", listOf("納会"), listOf("有休", "岩城"), ids, maxOpened = 0),
        ),
    )
}
