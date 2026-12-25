package dev.myclient.core

/** A single configurable value on a [Module]. Values are stored as strings for easy persistence. */
sealed class Setting<T : Any>(val name: String, val default: T) {
    var value: T = default

    abstract fun parse(raw: String): T?

    fun load(raw: String) {
        parse(raw)?.let { value = it }
    }

    /** Back to the value the setting started with. */
    fun reset() { value = default }

    class Bool(name: String, default: Boolean) : Setting<Boolean>(name, default) {
        override fun parse(raw: String) = raw.toBooleanStrictOrNull()
    }

    /** [labels] (optional): one name per value from range.first, shown as tappable chips instead of a slider (e.g. "Back", "Front"). */
    class Int(name: String, default: kotlin.Int, val range: IntRange = 0..100, val labels: List<String> = emptyList()) : Setting<kotlin.Int>(name, default) {
        override fun parse(raw: String) = raw.toIntOrNull()?.coerceIn(range)
    }

    class Float(name: String, default: kotlin.Float, val range: ClosedFloatingPointRange<kotlin.Float> = 0f..10f) :
        Setting<kotlin.Float>(name, default) {
        override fun parse(raw: String) = raw.toFloatOrNull()?.coerceIn(range)
    }

    /** [pick]: 0 = plain text, 1 = one item id, 2 = comma separated item/block ids (the menu offers tappable ids). */
    class Text(name: String, default: String, val pick: kotlin.Int = 0) : Setting<String>(name, default) {
        override fun parse(raw: String): String? = raw
    }
}
