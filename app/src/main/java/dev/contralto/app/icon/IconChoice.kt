package dev.contralto.app.icon

/**
 * Contralto's icon system (design: Main.dc.html / IconPicker.dc.html): 3 glyphs × 4 colourways. The owner picks one in
 * the アイコン screen; it is used by the launcher icon (one <activity-alias> per combination, exactly one enabled), the
 * floating button, the Quick Settings tile (glyph only) and the in-app previews. Pure Kotlin: unit-tested on the JVM.
 */
enum class Glyph { C, A, B }

enum class Colorway { NIGHT, BRASS, IVORY, GLASS }

/** Floating-button opacity (はっきり / 控えめ / 目立たない). */
enum class FloatAlpha(val value: Float) { FULL(1f), MID(0.75f), LOW(0.5f) }

enum class Edge { LEFT, RIGHT }

data class IconChoice(val glyph: Glyph = Glyph.C, val colorway: Colorway = Colorway.NIGHT) {
    companion object { val DEFAULT = IconChoice() }
}

object LauncherAliases {
    /** All 12 combinations, in a fixed order. */
    val all: List<IconChoice> = Glyph.entries.flatMap { g -> Colorway.entries.map { c -> IconChoice(g, c) } }

    /**
     * The alias class name for [choice] ("dev.contralto.app.LauncherCNight"): declared in AndroidManifest.xml as
     * ".LauncherCNight" (the namespace, not the applicationId, so the releaseTest suffix does not change it).
     */
    fun className(choice: IconChoice): String =
        "dev.contralto.app.Launcher" + choice.glyph.name + choice.colorway.name.lowercase().replaceFirstChar { it.uppercase() }

    /** Exactly one alias enabled: the chosen one. */
    fun wanted(choice: IconChoice): Map<String, Boolean> = all.associate { className(it) to (it == choice) }

    /** PackageManager's COMPONENT_ENABLED_STATE_* values (kept here so the logic stays testable). */
    const val STATE_DEFAULT = 0
    const val STATE_ENABLED = 1
    const val STATE_DISABLED = 2

    /** Whether an alias is enabled now: an explicit state, else the manifest default (only C/night is enabled there). */
    fun effectiveEnabled(className: String, state: Int): Boolean = when (state) {
        STATE_ENABLED -> true
        STATE_DISABLED -> false
        else -> className == className(IconChoice.DEFAULT)
    }

    /**
     * The changes to make, as (class name, enable) in a safe order: the new alias is enabled before the others are
     * disabled, so the launcher never has zero entries for Contralto. Aliases already in the wanted state are left alone.
     */
    fun changes(choice: IconChoice, stateOf: (String) -> Int): List<Pair<String, Boolean>> {
        val want = wanted(choice)
        val diff = want.filter { (name, on) -> effectiveEnabled(name, stateOf(name)) != on }
        return diff.filterValues { it }.toList() + diff.filterValues { !it }.toList()
    }
}

/** The minimal storage IconSettings needs (SharedPreferences on the phone, a map in tests). */
interface KeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
}

/** The icon screen's choices and the floating button's state, persisted in [store]. Unknown values read as defaults. */
class IconSettings(private val store: KeyValueStore) {
    var choice: IconChoice
        get() = IconChoice(
            enumOr(store.getString(KEY_GLYPH), Glyph.C),
            enumOr(store.getString(KEY_COLOR), Colorway.NIGHT),
        )
        set(v) { store.putString(KEY_GLYPH, v.glyph.name); store.putString(KEY_COLOR, v.colorway.name) }

    var floatAlpha: FloatAlpha
        get() = enumOr(store.getString(KEY_ALPHA), FloatAlpha.FULL)
        set(v) = store.putString(KEY_ALPHA, v.name)

    /** The floating button is off by default. */
    var floating: Boolean
        get() = store.getString(KEY_FLOATING) == "true"
        set(v) = store.putString(KEY_FLOATING, v.toString())

    var edge: Edge
        get() = enumOr(store.getString(KEY_EDGE), Edge.RIGHT)
        set(v) = store.putString(KEY_EDGE, v.name)

    /** Vertical position as a fraction of the usable height (0 = top, 1 = bottom). */
    var yFraction: Float
        get() = store.getString(KEY_Y)?.toFloatOrNull()?.takeIf { !it.isNaN() }?.coerceIn(0f, 1f) ?: DEFAULT_Y
        set(v) = store.putString(KEY_Y, v.coerceIn(0f, 1f).toString())

    private inline fun <reified E : Enum<E>> enumOr(s: String?, default: E): E =
        enumValues<E>().firstOrNull { it.name == s } ?: default

    companion object {
        const val PREFS = "icon"
        const val DEFAULT_Y = 0.6f
        private const val KEY_GLYPH = "glyph"
        private const val KEY_COLOR = "colorway"
        private const val KEY_ALPHA = "floatAlpha"
        private const val KEY_FLOATING = "floating"
        private const val KEY_EDGE = "edge"
        private const val KEY_Y = "y"
    }
}

/** Where the floating button snaps when released: the nearer side edge. */
object FloatingPlacement {
    fun edgeFor(centerX: Int, screenWidth: Int): Edge = if (centerX * 2 < screenWidth) Edge.LEFT else Edge.RIGHT

    /** x of the button's left side at [edge], [margin] from the screen side. */
    fun x(edge: Edge, screenWidth: Int, size: Int, margin: Int): Int =
        if (edge == Edge.LEFT) margin else (screenWidth - size - margin).coerceAtLeast(0)

    /** y from the stored fraction, inside [top]..[bottom] (the usable area, system bars excluded). */
    fun y(fraction: Float, top: Int, bottom: Int, size: Int): Int {
        val span = (bottom - top - size).coerceAtLeast(0)
        return top + (fraction.coerceIn(0f, 1f) * span).toInt()
    }

    fun fraction(y: Int, top: Int, bottom: Int, size: Int): Float {
        val span = (bottom - top - size).coerceAtLeast(1)
        return ((y - top).toFloat() / span).coerceIn(0f, 1f)
    }
}
