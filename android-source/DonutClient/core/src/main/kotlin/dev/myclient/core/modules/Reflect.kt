package dev.myclient.core.modules

/**
 * Small reflection helpers so modules keep compiling when the protocol library renames or retypes
 * a field between game versions (same idea Freecam already uses for vectors).
 */
internal object Reflect {

    private class M(val m: java.lang.reflect.Method?)

    // Looking a method up by name is slow; packets are read thousands of times a second, so every lookup is remembered.
    private val getters = java.util.concurrent.ConcurrentHashMap<Class<*>, java.util.concurrent.ConcurrentHashMap<String, M>>()
    private val setters = java.util.concurrent.ConcurrentHashMap<Class<*>, java.util.concurrent.ConcurrentHashMap<String, M>>()
    private val beans = java.util.concurrent.ConcurrentHashMap<Class<*>, List<Array<java.lang.reflect.Method>>>()

    /** Builds a 3-float vector of the same class as [sample] (e.g. a packet's position). */
    fun vec3(sample: Any, x: Float, y: Float, z: Float): Any {
        val cls = sample.javaClass
        val f = java.lang.Float.TYPE
        try {
            return cls.getMethod("from", f, f, f).invoke(null, x, y, z)
        } catch (_: Throwable) {
        }
        return cls.getConstructor(f, f, f).newInstance(x, y, z)
    }

    /** Calls setX(value) for property "X". Returns false when there is no such setter. */
    fun set(target: Any, prop: String, value: Any?): Boolean {
        val cls = target.javaClass
        val inner = setters.getOrPut(cls) { java.util.concurrent.ConcurrentHashMap() }
        val entry = inner.getOrPut(prop) { M(cls.methods.firstOrNull { it.name == "set$prop" && it.parameterCount == 1 }) }
        val m = entry.m ?: return false
        return try { m.invoke(target, value); true } catch (_: Throwable) { false }
    }

    /** Reads property "X" through getX() / isX(). */
    fun get(target: Any, prop: String): Any? {
        val cls = target.javaClass
        val inner = getters.getOrPut(cls) { java.util.concurrent.ConcurrentHashMap() }
        val entry = inner.getOrPut(prop) {
            // newer protocol builds name accessors record-style: identifier() instead of getIdentifier()
            val found = runCatching { cls.getMethod("get$prop") }.getOrNull() ?: runCatching { cls.getMethod("is$prop") }.getOrNull()
                ?: runCatching { cls.getMethod(prop.replaceFirstChar { it.lowercaseChar() }) }.getOrNull()
            // A public method of a non-public class (e.g. the library's own item definition class) throws IllegalAccessException
            // when called from here, which used to turn every item id into "" - so open it up once.
            if (found != null) runCatching { found.isAccessible = true }
            M(found)
        }
        val m = entry.m
        if (m != null) {
            try { return m.invoke(target) } catch (_: Throwable) { }
        }
        return field(target, prop)
    }

    /** Last resort: read the field itself (public, or private made accessible) when there is no usable getter. */
    private fun field(target: Any, prop: String): Any? {
        val names = listOf(prop.replaceFirstChar { it.lowercaseChar() }, prop)
        var c: Class<*>? = target.javaClass
        while (c != null && c != Any::class.java) {
            for (n in names) {
                try {
                    val f = c.getDeclaredField(n)
                    f.isAccessible = true
                    return f.get(target)
                } catch (_: Throwable) { }
            }
            c = c.superclass
        }
        return null
    }

    /** Short description of an object for diagnostics: class + toString (cut). */
    fun dump(o: Any?): String {
        if (o == null) return "null"
        val str = try { o.toString() } catch (_: Throwable) { "?" }
        return o.javaClass.simpleName + " " + (if (str.length > 140) str.take(140) + "..." else str)
    }

    /**
     * Copies the contents of every list/set property that has a getter but NO setter (copyBean can't reach those, e.g. a
     * packet's inputData or playerActions) from [from] into the matching collection of [to].
     */
    fun copyCollections(from: Any, to: Any) {
        val cls = from.javaClass
        for (m in cls.methods) {
            if (m.parameterCount != 0 || !m.name.startsWith("get") || !java.util.Collection::class.java.isAssignableFrom(m.returnType)) continue
            val base = m.name.substring(3)
            if (cls.methods.any { it.name == "set$base" && it.parameterCount == 1 }) continue
            try {
                val src = m.invoke(from) as? Collection<*> ?: continue
                @Suppress("UNCHECKED_CAST")
                val dst = m.invoke(to) as? MutableCollection<Any?> ?: continue
                if (src !== dst) dst.addAll(src)
            } catch (_: Throwable) { }
        }
    }

    /** Copies every property that has both a getter and a setter from [from] to [to] (same class). */
    fun copyBean(from: Any, to: Any) {
        val cls = from.javaClass
        val pairs = beans.getOrPut(cls) {
            val list = ArrayList<Array<java.lang.reflect.Method>>()
            for (m in cls.methods) {
                if (!m.name.startsWith("set") || m.parameterCount != 1) continue
                val base = m.name.substring(3)
                val getter = runCatching { cls.getMethod("get$base") }.getOrNull()
                    ?: runCatching { cls.getMethod("is$base") }.getOrNull()
                    ?: continue
                list.add(arrayOf(m, getter))
            }
            list
        }
        for (pair in pairs) {
            try { pair[0].invoke(to, pair[1].invoke(from)) } catch (_: Throwable) { }
        }
    }
}

/** Class name of a packet without building a new string every time (getSimpleName allocates on Android). */
internal object PacketNames {
    private val names = java.util.concurrent.ConcurrentHashMap<Class<*>, String>()
    fun of(p: Any): String = names.getOrPut(p.javaClass) { p.javaClass.simpleName }
}

/** Hash used by Bedrock 1.21.80+ as the "runtime id" of a block state (FNV-1a over the state's little-endian NBT). */
internal object BlockHash {

    fun of(name: String, states: Map<String, Any> = emptyMap()): Int {
        val out = java.io.ByteArrayOutputStream()
        fun u8(v: Int) = out.write(v)
        fun short(v: Int) { out.write(v and 0xFF); out.write((v ushr 8) and 0xFF) }
        fun int(v: Int) { for (i in 0..3) out.write((v ushr (8 * i)) and 0xFF) }
        fun str(s: String) { val b = s.toByteArray(Charsets.UTF_8); short(b.size); out.write(b) }

        u8(10); str("")                          // root compound
        u8(8); str("name"); str(name)
        u8(10); str("states")
        for ((k, v) in states.toSortedMap()) {
            when (v) {
                is String -> { u8(8); str(k); str(v) }
                is Int -> { u8(3); str(k); int(v) }
                is Boolean -> { u8(1); str(k); u8(if (v) 1 else 0) }
                else -> error("unsupported state type")
            }
        }
        u8(0)                                    // end of states
        u8(0)                                    // end of root

        var h = 0x811c9dc5.toInt()
        for (b in out.toByteArray()) {
            h = h xor (b.toInt() and 0xFF)
            h *= 0x01000193
        }
        return h
    }

    val AIR: Int = of("minecraft:air")           // -604749536
}

/**
 * Lets Freecam and ThirdPersonEsp ask X-ray to be active without touching the X-ray switch itself.
 * Freecam wins when both are on (the free camera flies through "air"; third person keeps blocks solid so you can still walk).
 */
object SeeThrough {
    @Volatile var freecamForce = false
    /** What the free camera hides: 0 = natural terrain only (everything players built stays visible), 1 = everything except ores / storage. */
    @Volatile var freecamStyle = 0

    @Volatile var thirdForce = false
    /** Same meaning as [freecamStyle]. */
    @Volatile var thirdStyle = 0
    /** How hidden blocks look in third person: 0 = barrier (invisible but still solid), 1 = glass, 2 = air (exactly like Freecam). */
    @Volatile var thirdMode = 0

    @Volatile var refreshHook: (() -> Unit)? = null

    /** True when any module wants X-ray active. */
    val force: Boolean get() = freecamForce || thirdForce
    /** 0 = hide natural terrain only, 1 = hide everything except ores / storage. */
    val style: Int get() = if (freecamForce) freecamStyle else thirdStyle
    /** Replacement block: 0 barrier, 1 glass, 2 air. */
    val mode: Int get() = if (freecamForce) 2 else thirdMode

    fun setFreecam(on: Boolean) {
        if (freecamForce == on) return
        freecamForce = on
        refreshHook?.invoke()
    }

    /** Called by ThirdPersonEsp on every movement packet; only does work when something really changed. */
    fun setThird(on: Boolean, style: Int, mode: Int) {
        val st = style.coerceIn(0, 1)
        val md = mode.coerceIn(0, 2)
        if (thirdForce == on && thirdStyle == st && thirdMode == md) return
        thirdForce = on; thirdStyle = st; thirdMode = md
        refreshHook?.invoke()
    }
}

/**
 * Block ids typed in by hand (DonutSMP numbers its blocks, so names alone do not always work).
 * Entries look like `123`, `123=Diamond` or `diamond_ore=123`, separated by commas, semicolons or new lines.
 * [espOres] come from BlockEsp's manualIds and [thirdKeep] from ThirdPersonEsp's keepIds: X-ray never hides them.
 * [air] / [barrier] override the learned air id / the hide-block used by X-ray, Freecam and third person.
 */
internal object ManualIds {
    @Volatile var espOres: Set<Int> = emptySet()
        private set
    @Volatile var thirdKeep: Set<Int> = emptySet()
        private set
    @Volatile var air: Int? = null
        private set
    @Volatile var barrier: Int? = null
        private set
    /** Goes up on every change, so X-ray knows to rebuild its lists and re-send the chunks. */
    @Volatile var version = 0
        private set

    val keepAll: Set<Int> get() = espOres + thirdKeep

    /** id + label pairs from typed text. */
    fun parse(text: String): List<Pair<Int, String>> {
        val out = ArrayList<Pair<Int, String>>()
        for (part in text.split(',', ';', '\n')) {
            val p = part.trim()
            if (p.isEmpty()) continue
            val left = p.substringBefore('=').trim()
            val right = if ('=' in p) p.substringAfter('=').trim() else ""
            val leftId = left.toIntOrNull()
            val rightId = right.toIntOrNull()
            when {
                leftId != null -> out += leftId to right.ifEmpty { "Block $leftId" }
                rightId != null -> out += rightId to left.removePrefix("minecraft:").replace('_', ' ').replaceFirstChar { it.uppercase() }
            }
        }
        return out
    }

    fun setEsp(text: String) {
        val s = parse(text).map { it.first }.toSet()
        if (s != espOres) { espOres = s; version++ }
    }

    fun setThird(keepText: String, airText: String, barrierText: String) {
        val k = parse(keepText).map { it.first }.toSet()
        val a = airText.trim().toIntOrNull()
        val b = barrierText.trim().toIntOrNull()
        if (k != thirdKeep || a != air || b != barrier) { thirdKeep = k; air = a; barrier = b; version++ }
    }
}
