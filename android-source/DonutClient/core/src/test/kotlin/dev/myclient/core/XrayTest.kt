package dev.myclient.core

import dev.myclient.core.modules.BlockHash
import dev.myclient.core.modules.Xray
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class XrayTest {

    private fun varI(out: ByteArrayOutputStream, v: Int) {
        var u = (v shl 1) xor (v shr 31)
        while (true) {
            if ((u and 0x7F.inv()) == 0) { out.write(u); return }
            out.write((u and 0x7F) or 0x80)
            u = u ushr 7
        }
    }

    /** One version-9 section with a 1-bit storage: palette [first, second]. */
    private fun section(first: Int, second: Int): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(9); o.write(1); o.write(0)          // version, storages, y
        o.write((1 shl 1) or 1)                     // 1 bit per block, network format
        o.write(ByteArray(128 * 4))                 // 4096 one-bit indices
        varI(o, 2); varI(o, first); varI(o, second)
        o.write(byteArrayOf(1, 2, 3))               // pretend biome / block-entity tail
        return o.toByteArray()
    }

    @Test fun airHashMatchesTheKnownValue() {
        assertEquals(-604749536, BlockHash.AIR)
    }

    @Test fun replacesEverythingNotOnTheKeepList() {
        val stone = BlockHash.of("minecraft:stone")
        val diamond = BlockHash.of("minecraft:diamond_ore")
        val barrier = BlockHash.of("minecraft:barrier")
        val src = section(stone, diamond)
        val out = Xray.Rewriter(src, false, setOf(BlockHash.AIR, diamond), null, barrier).run(1)
        assertNotNull(out)
        assertEquals(section(barrier, diamond).toList(), out.toList())
    }

    @Test fun leavesChunkAloneWhenNothingToHide() {
        val diamond = BlockHash.of("minecraft:diamond_ore")
        val src = section(BlockHash.AIR, diamond)
        assertNull(Xray.Rewriter(src, false, setOf(BlockHash.AIR, diamond), null, 0).run(1))
    }

    @Test fun terrainStyleHidesOnlyTheTerrain() {
        val stone = BlockHash.of("minecraft:stone")
        val chest = BlockHash.of("minecraft:sea_lantern")        // something a player built
        val src = section(stone, chest)
        val out = Xray.Rewriter(src, false, emptySet(), setOf(stone), BlockHash.AIR).run(1)
        assertNotNull(out)
        assertEquals(section(BlockHash.AIR, chest).toList(), out.toList())
    }

    @Test fun numberedIdsWork() {
        // numbered ids: stone = 1, a built block = 2, air = 7
        val src = section(1, 2)
        val out = Xray.Rewriter(src, false, emptySet(), setOf(1), 7).run(1)
        assertNotNull(out)
        assertEquals(section(7, 2).toList(), out.toList())
    }
}
