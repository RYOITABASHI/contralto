package dev.contralto.core.cache

/**
 * Which steps of a finished brain run are worth recording as a multi-step recipe.
 *
 * A brain run may take a detour: open a stale sub-page, notice it, go Back, then take the right branch. Recording
 * every step per screen made the replay follow the detour (seen on the Fold6: B2 replayed in 0.5 s and ended on the
 * connections page). A detour is any stretch that starts and ends on the same screen signature; it is cut out, so
 * the recipe is the direct path from the first screen to the end screen.
 */
object RecipePath {
    /**
     * @param sigs screen signature before each executed step, in order
     * @param endSig signature of the screen the run ended on
     * @return indices of the steps to keep (empty when the run ends where it started)
     */
    fun direct(sigs: List<String>, endSig: String): List<Int> {
        val all = sigs + endSig
        val kept = ArrayList<Int>()
        var i = 0
        while (i < sigs.size) {
            val back = all.lastIndexOf(all[i])
            if (back > i) { i = back; continue } // steps i until back return to this screen: a detour
            kept += i
            i++
        }
        return kept
    }
}
