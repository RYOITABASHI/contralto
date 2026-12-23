package dev.contralto.core.safety

import dev.contralto.core.Action
import dev.contralto.core.SafetyPolicy
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.Verdict

/**
 * Test-harness limits on top of the real policy, for brain runs on a personal phone (debug op "harness:<pkgs>"):
 * nothing runs on a screen of a package outside [allowed] except Back / Home (to get out), no app outside it is
 * opened, and text is typed only into Chrome's address bar or the calculator. Never used in normal operation.
 */
class HarnessLimits(private val inner: SafetyPolicy, private val allowed: Set<String>) : SafetyPolicy {
    override fun check(action: Action, screen: ScreenSnapshot): Verdict {
        val exit = action is Action.Back || action is Action.Home || action is Action.Done || action is Action.Refuse || action is Action.Answer
        // An empty background display (no window yet) has nothing on it to protect.
        if (!exit && screen.packageName.isNotEmpty() && screen.packageName !in allowed) return Verdict.Block("harness: ${screen.packageName} is outside the test apps")
        when (action) {
            is Action.LaunchApp -> if (action.packageName !in allowed) return Verdict.Block("harness: ${action.packageName} is outside the test apps")
            is Action.OpenUrl -> if ((action.packageName ?: CHROME) !in allowed) return Verdict.Block("harness: browser outside the test apps")
            is Action.TypeText -> if (!typingAllowed(action, screen)) return Verdict.Block("harness: typing only in Chrome's address bar or the calculator")
            else -> {}
        }
        return inner.check(action, screen)
    }

    private fun typingAllowed(a: Action.TypeText, screen: ScreenSnapshot): Boolean {
        if (screen.packageName.endsWith("calculator")) return true
        if (screen.packageName != CHROME) return false
        val node = (a.nodeId?.let { id -> screen.nodes.firstOrNull { it.id == id } }) ?: screen.nodes.filter { it.editable }.singleOrNull()
        return node?.resourceId?.endsWith("/url_bar") == true
    }

    companion object { const val CHROME = "com.android.chrome" }
}
