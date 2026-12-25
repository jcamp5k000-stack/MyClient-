package dev.myclient.core

import dev.myclient.core.modules.SeeThrough
import dev.myclient.core.modules.ThirdPersonEsp
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConfigTest {
    private val ctx = object : ClientContext {
        override fun sendToClient(packet: BedrockPacket) {}
        override fun sendToServer(packet: BedrockPacket) {}
        override fun log(message: String) {}
    }

    private class Sample : Module("Sample") {
        val n = setting(Setting.Int("n", 5, 0..10))
    }

    @Test fun bundleRoundTripsSections() {
        val a = Properties().apply { setProperty("Esp.enabled", "true"); setProperty("KillAura.range", "3.5") }
        val b = Properties().apply { setProperty("name", "a=b c") }
        val text = ConfigBundle.write(linkedMapOf("current" to a, "config:pvp" to b))
        assertTrue(ConfigBundle.isBundle(text))
        val back = ConfigBundle.read(text)
        assertEquals(listOf("current", "config:pvp"), back.keys.toList())
        assertEquals("true", back["current"]!!.getProperty("Esp.enabled"))
        assertEquals("3.5", back["current"]!!.getProperty("KillAura.range"))
        assertEquals("a=b c", back["config:pvp"]!!.getProperty("name"))
    }

    @Test fun nonBundleTextIsRejected() {
        assertFalse(ConfigBundle.isBundle("hello"))
    }

    @Test fun propertiesRoundTrip() {
        val s = Sample()
        val mm = ModuleManager(ctx).apply { register(s) }
        s.n.value = 8
        s.setEnabled(true)
        val p = mm.toProperties()
        s.n.value = 1
        s.setEnabled(false)
        mm.applyProperties(p)
        assertEquals(8, s.n.value)
        assertTrue(s.enabled)
    }

    @Test fun panicSwitchesEverythingOffAndResetRestoresDefaults() {
        val s = Sample()
        val mm = ModuleManager(ctx).apply { register(s) }
        s.setEnabled(true)
        s.n.value = 9
        assertEquals(1, mm.panic())
        assertFalse(s.enabled)
        mm.resetAllSettings()
        assertEquals(5, s.n.value)
    }

    @Test fun thirdPersonAsksForSeeThrough() {
        val t = ThirdPersonEsp()
        t.setEnabled(true)
        assertTrue(SeeThrough.thirdForce)
        assertEquals(0, SeeThrough.mode)      // barrier: hidden blocks stay solid
        assertEquals(1, SeeThrough.style)     // X-ray look: everything hidden except ores / storage
        SeeThrough.setFreecam(true)
        assertEquals(2, SeeThrough.mode)      // the free camera flies through air and wins
        SeeThrough.setFreecam(false)
        t.setEnabled(false)
        assertFalse(SeeThrough.thirdForce)
    }
}
