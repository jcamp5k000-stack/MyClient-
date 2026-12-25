package dev.myclient.core.net

import org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition
import org.cloudburstmc.protocol.bedrock.definition.DefinitionRegistry

/**
 * Accepts any block runtime id, so packets decode on every game version without shipping a
 * version-specific block palette. Modules only see the numeric id.
 */
object LenientBlockRegistry : DefinitionRegistry<BlockDefinition> {
    private class Def(private val id: Int) : BlockDefinition {
        override fun runtimeId() = id
        override fun equals(other: Any?) = other is Def && other.id == id
        override fun hashCode() = id
    }

    override fun getDefinition(runtimeId: Int): BlockDefinition = Def(runtimeId)
    override fun isRegistered(definition: BlockDefinition?) = definition != null
}
