package dev.myclient.core

/**
 * Official mode: the relay passes your game through untouched and only the "make the game lighter" modules can be switched on
 * (every PERF module plus a few that only hide things). Nothing that changes how you play is available.
 */
object Official {
    @Volatile var active = false

    private val extra = setOf("MuteSounds", "HideTitles", "NoHurtCam", "NoFog")

    fun allowed(m: Module): Boolean = m.category == Category.PERF || m.name in extra

    val presetNames = listOf("Off", "Light", "Strong", "Extreme")
    val presetInfo = listOf(
        "Nothing is changed.",
        "Drops particles and rain, far footsteps and hits. Render distance stays yours.",
        "Light + render distance capped at 10 chunks and no hurt-camera shake.",
        "Strong + render distance 6 chunks, far sounds from 16 blocks, no on-screen titles. Biggest gain, shortest view.",
    )

    /** Sets the FPS modules for a boost level (0 = off ... 3 = extreme). Takes full effect when you connect or rejoin. */
    fun applyPreset(mm: ModuleManager, level: Int) {
        fun mod(n: String) = mm.modules.firstOrNull { it.name == n }
        fun setInt(m: Module?, key: String, v: Int) { (m?.settings?.firstOrNull { it.name == key } as? Setting.Int)?.value = v }
        fun setBool(m: Module?, key: String, v: Boolean) { (m?.settings?.firstOrNull { it.name == key } as? Setting.Bool)?.value = v }
        val fps = mod("FpsBoost")
        setBool(fps, "particles", true); setBool(fps, "levelParticles", true); setBool(fps, "weather", true)
        setInt(fps, "chunkCap", when (level) { 2 -> 10; 3 -> 6; else -> 0 })
        setInt(fps, "farSoundRange", when (level) { 1 -> 48; 2 -> 32; 3 -> 16; else -> 0 })
        val on = level > 0
        for (n in listOf("FpsBoost", "NoParticles", "NoWeather")) mod(n)?.setEnabled(on)
        mod("NoHurtCam")?.setEnabled(level >= 2)
        mod("HideTitles")?.setEnabled(level >= 3)
    }
}
