package dev.myclient.core

import dev.myclient.core.modules.ManualIds
import kotlin.test.Test
import kotlin.test.assertEquals

class ManualIdsTest {
    @Test fun parsesAllThreeShapes() {
        val r = ManualIds.parse("123, 456=Diamond; diamond_ore=789\nnonsense")
        assertEquals(listOf(123 to "Block 123", 456 to "Diamond", 789 to "Diamond ore"), r)
    }

    @Test fun setThirdBumpsVersionOnlyOnChange() {
        ManualIds.setThird("", "", "")
        val v = ManualIds.version
        ManualIds.setThird("5", "12", "34")
        assertEquals(v + 1, ManualIds.version)
        ManualIds.setThird("5", "12", "34")
        assertEquals(v + 1, ManualIds.version)
        assertEquals(12, ManualIds.air)
        ManualIds.setThird("", "", "")
    }
}
