package dev.contralto.core.mode

/**
 * Brain-loop guard: the model pressed Back and clicked in turn in the Settings pane for 13 steps without getting
 * anywhere (2026-12-18). Given the actions done so far (signatures like "Back", "ClickNode:12") and the next one:
 * - more than [MAX_BACKS] Backs in a row → stop;
 * - going in and straight back out twice (A, Back, A, Back — or three Backs among the last six with that rhythm) → stop.
 */
object LoopGuard {
    enum class Stop { TOO_MANY_BACKS, BACK_LOOP }

    const val MAX_BACKS = 2

    fun check(done: List<String>, next: String): Stop? {
        val all = done + next
        if (all.takeLastWhile { it == "Back" }.size > MAX_BACKS) return Stop.TOO_MANY_BACKS
        if (all.size >= 4) {
            val t = all.takeLast(4)
            val inOut = (t[1] == "Back" && t[3] == "Back" && t[0] != "Back" && t[2] != "Back") ||
                (t[0] == "Back" && t[2] == "Back" && t[1] != "Back" && t[3] != "Back")
            if (inOut && (t[0] == t[2] || t[1] == t[3] || all.takeLast(6).count { it == "Back" } >= 3)) return Stop.BACK_LOOP
        }
        return null
    }
}
