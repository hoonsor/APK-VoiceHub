package tw.hoonsor.voicehub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.agent.VolumeSteps

class VolumeStepsTest {
    /** 倬的 OPPO（ColorOS）媒體音量是 0～160：原本 34（21%），要 30% → 48；一格 10，調到 44 不夠、54 算到了 */
    @Test fun fineGrainedColorOs() {
        assertEquals(48, VolumeSteps.target(160, 30))
        assertFalse(VolumeSteps.closeEnough(34, 48, 160))
        assertTrue(VolumeSteps.closeEnough(54, 48, 160))
        assertFalse(VolumeSteps.reached(44, 48, raising = true))
        assertTrue(VolumeSteps.reached(54, 48, raising = true))
    }

    /** 一般手機 15 段：要剛好 */
    @Test fun normalSteps() {
        assertEquals(5, VolumeSteps.target(15, 30))
        assertTrue(VolumeSteps.closeEnough(5, 5, 15))
        assertFalse(VolumeSteps.closeEnough(4, 5, 15))
        assertTrue(VolumeSteps.reached(3, 5, raising = false))
        assertEquals(15, VolumeSteps.target(15, 150))
    }

    @Test fun outputLabel() {
        assertEquals("藍牙", VolumeSteps.outputLabel(listOf(8)))
        assertEquals("手機喇叭", VolumeSteps.outputLabel(listOf(2)))
        assertEquals("不明", VolumeSteps.outputLabel(emptyList()))
    }
}
