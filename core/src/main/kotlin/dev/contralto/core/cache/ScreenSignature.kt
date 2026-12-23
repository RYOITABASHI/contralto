package dev.contralto.core.cache

import dev.contralto.core.ScreenSnapshot
import java.security.MessageDigest

/**
 * Screen signature = packageName | activityName | screen size | hash of the structural skeleton.
 *
 * The screen size is part of it because folding / unfolding the Fold6 changes the layout (two-pane
 * Settings unfolded, one pane folded), so a recipe recorded unfolded must not replay folded.
 *
 * The skeleton is the *set* of distinct (className, resourceId) pairs of visible clickable
 * nodes. Text is excluded (it is volatile) and a set is used so lists of different lengths
 * still give the same signature.
 */
object ScreenSignature {
    fun of(screen: ScreenSnapshot): String {
        val skeleton = screen.nodes.asSequence()
            .filter { it.clickable && it.visibleToUser }
            .map { "${it.className.orEmpty()}#${it.resourceId.orEmpty()}" }
            .toSortedSet()
        val md = MessageDigest.getInstance("SHA-256")
        skeleton.forEach { md.update(it.toByteArray(Charsets.UTF_8)); md.update(0) }
        val hex = md.digest().take(8).joinToString("") { "%02x".format(it) }
        return "${screen.packageName}|${screen.activityName.orEmpty()}|${screen.screenWidth}x${screen.screenHeight}|$hex"
    }
}
