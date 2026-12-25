package dev.myclient.core

import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.TextPacket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ModuleManagerTest {
    private val logs = mutableListOf<String>()
    private val ctx = object : ClientContext {
        override fun sendToClient(packet: BedrockPacket) {}
        override fun sendToServer(packet: BedrockPacket) {}
        override fun log(message: String) { logs += message }
    }

    private class Blocker : Module("Blocker") {
        override fun onClientBound(packet: BedrockPacket) = true
    }

    @Test fun disabledModulesAreSkipped() {
        val mm = ModuleManager(ctx).apply { register(Blocker()) }
        assertFalse(mm.dispatchClientBound(TextPacket()))
        mm.get("blocker")!!.setEnabled(true)
        assertTrue(mm.dispatchClientBound(TextPacket()))
    }

    @Test fun crashingModuleIsDisabled() {
        val bad = object : Module("Bad") {
            override fun onClientBound(packet: BedrockPacket): Boolean = error("boom")
        }
        val mm = ModuleManager(ctx).apply { register(bad) }
        bad.setEnabled(true)
        mm.dispatchClientBound(TextPacket())
        assertFalse(bad.enabled)
        assertEquals(1, logs.size)
    }
}

class InputPipelineTest {
    private val sent = mutableListOf<BedrockPacket>()
    private val ctx = object : ClientContext {
        override fun sendToClient(packet: BedrockPacket) {}
        override fun sendToServer(packet: BedrockPacket) { sent += packet }
        override fun log(message: String) {}
    }

    private class Editor(name: String, val mark: org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData) : Module(name) {
        override val editsInput get() = true
        override fun editInput(packet: org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket) { packet.inputData.add(mark) }
    }

    @Test fun twoEditorsShareOneCopy() {
        val a = Editor("A", org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData.UP)
        val b = Editor("B", org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData.SPRINTING)
        val mm = ModuleManager(ctx).apply { register(a); register(b) }
        a.setEnabled(true); b.setEnabled(true)
        val original = org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket()
        assertTrue(mm.dispatchServerBound(original))              // original is dropped...
        assertEquals(1, sent.size)                                // ...and exactly one edited copy is sent
        val copy = sent[0] as org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
        assertTrue(copy.inputData.contains(org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData.UP))
        assertTrue(copy.inputData.contains(org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData.SPRINTING))
    }

    @Test fun noEditorsMeansPacketPassesUntouched() {
        val mm = ModuleManager(ctx)
        assertFalse(mm.dispatchServerBound(org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket()))
        assertEquals(0, sent.size)
    }
}
