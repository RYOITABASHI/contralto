package dev.contralto.app.icon

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import dev.contralto.app.R

/** SharedPreferences "icon" as a [KeyValueStore]. */
class PrefsStore(context: Context) : KeyValueStore {
    private val prefs = context.applicationContext.getSharedPreferences(IconSettings.PREFS, Context.MODE_PRIVATE)
    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun putString(key: String, value: String) { prefs.edit().putString(key, value).apply() }
}

fun iconSettings(context: Context) = IconSettings(PrefsStore(context))

/** Drawables and colours of the icon system. */
object IconAssets {
    /** The white glyph (tinted where used): tile, floating button, previews. */
    fun glyphRes(g: Glyph): Int = when (g) {
        Glyph.C -> R.drawable.ic_glyph_c
        Glyph.A -> R.drawable.ic_glyph_a
        Glyph.B -> R.drawable.ic_glyph_b
    }

    /** Background / glyph colours of a colourway on the floating button (glass is translucent there). */
    fun background(c: Colorway): Int = when (c) {
        Colorway.NIGHT -> 0xFF17131C.toInt()
        Colorway.BRASS -> 0xFFD2AE6A.toInt()
        Colorway.IVORY -> 0xFFEFE8DD.toInt()
        Colorway.GLASS -> 0x8C28242E.toInt() // rgba(40,36,46,.55)
    }

    fun foreground(c: Colorway): Int = when (c) {
        Colorway.NIGHT -> 0xFFD2AE6A.toInt()
        Colorway.BRASS, Colorway.IVORY -> 0xFF17131C.toInt()
        Colorway.GLASS -> 0xFFFFFFFF.toInt()
    }

    fun glyphName(g: Glyph): Int = when (g) {
        Glyph.C -> R.string.icon_glyph_c
        Glyph.A -> R.string.icon_glyph_a
        Glyph.B -> R.string.icon_glyph_b
    }

    fun colorName(c: Colorway): Int = when (c) {
        Colorway.NIGHT -> R.string.icon_color_night
        Colorway.BRASS -> R.string.icon_color_brass
        Colorway.IVORY -> R.string.icon_color_ivory
        Colorway.GLASS -> R.string.icon_color_glass
    }

    fun alphaName(a: FloatAlpha): Int = when (a) {
        FloatAlpha.FULL -> R.string.icon_alpha_full
        FloatAlpha.MID -> R.string.icon_alpha_mid
        FloatAlpha.LOW -> R.string.icon_alpha_low
    }
}

/** Switches the launcher icon: enables the chosen <activity-alias>, then disables the others (DONT_KILL_APP). */
object LauncherIcons {
    private const val TAG = "contralto.icon"

    fun apply(context: Context, choice: IconChoice) {
        val pm = context.packageManager
        val pkg = context.packageName
        val changes = LauncherAliases.changes(choice) { name ->
            runCatching { pm.getComponentEnabledSetting(ComponentName(pkg, name)) }.getOrDefault(LauncherAliases.STATE_DEFAULT)
        }
        for ((name, on) in changes) {
            runCatching {
                pm.setComponentEnabledSetting(ComponentName(pkg, name),
                    if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP)
            }.onFailure { Log.w(TAG, "alias $name not changed", it) }
        }
        if (changes.isNotEmpty()) Log.i(TAG, "launcher icon: ${choice.glyph}/${choice.colorway} (${changes.size} changes)")
    }

    /** The saved choice and the enabled alias agree (cheap when they already do). */
    fun sync(context: Context) = apply(context, iconSettings(context).choice)
}
