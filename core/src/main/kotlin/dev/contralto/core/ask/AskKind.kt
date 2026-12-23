package dev.contralto.core.ask

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Where the answer to a question is. [OWN] is the only one that leads to the mail and the calendar; the others are real
 * alternatives, because the model rarely says "none of these" (see PagePrompt).
 */
enum class AskKind(val key: String, val means: String) {
    OWN("OWN_MAIL_OR_CALENDAR", "only this user's own mails or calendar can tell: their appointments, bookings, orders, deliveries and plans, what a person or company told them, what they have to bring, pay or hand in"),
    PUBLIC("PUBLIC", "the same for everybody, found on the web: opening hours, usual prices, public holidays and events, release dates, weather, routes, facts, how-to"),
    PHONE("PHONE", "about this phone now: what is on its screen, battery, storage, network, its photos, the music playing, its settings"),
    OTHER("OTHER", "small talk, a calculation, a translation, or about the assistant itself"),
}

/** A model that can be held to a closed list of answers. */
interface ChoiceModel {
    /** One of [options], or null when the answer is none of them. */
    suspend fun choose(messages: List<AskMessage>, options: List<String>): String?
}

/** One short call: the question in, one [AskKind] out. It decides nothing else; the code checks come first ([AskRouter]). */
object AskSorter {
    val SYSTEM: String = "You sort one spoken question of a phone user by where its answer is. The question comes from speech recognition.\n" +
        AskKind.entries.joinToString("\n") { "${it.key}: ${it.means}" } +
        "\nWould a stranger get the same answer? Then it is PUBLIC, also when it names a kind of place or event that the user could have an appointment with.\n" +
        "Reply with one JSON object: {\"answer\":\"<KEY>\"}"

    /** Invented, and none of them in a test set. */
    private val EXAMPLES = listOf(
        "ピアノの調律の人、いつ来るんだっけ" to AskKind.OWN,
        "ピアノの調律って普通いくらかかるの" to AskKind.PUBLIC,
        "What did Dana say about the tent?" to AskKind.OWN,
        "Is the museum open on Mondays?" to AskKind.PUBLIC,
        "音量って今どのくらい？" to AskKind.PHONE,
        "家长会几点开始来着？" to AskKind.OWN,
        "春节放几天假？" to AskKind.PUBLIC,
        "你会唱歌吗？" to AskKind.OTHER,
    )

    fun messages(command: String): List<AskMessage> = listOf(AskMessage("system", SYSTEM)) +
        EXAMPLES.flatMap { (q, k) -> listOf(AskMessage("user", q), AskMessage("assistant", "{\"answer\":\"${k.key}\"}")) } + AskMessage("user", command)

    /** Null: no usable answer in time. Then the command goes on as if there were no such question. */
    suspend fun sort(model: ChoiceModel, command: String, timeoutMs: Long = 8_000): AskKind? = try {
        withTimeoutOrNull(timeoutMs) { model.choose(messages(command), AskKind.entries.map { it.key }) }?.let { a -> AskKind.entries.firstOrNull { it.key == a } }
    } catch (e: CancellationException) { throw e } catch (e: AskModelException) { null }
}
