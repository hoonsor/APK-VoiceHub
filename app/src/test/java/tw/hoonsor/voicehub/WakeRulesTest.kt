package tw.hoonsor.voicehub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.wake.WakePreset
import tw.hoonsor.voicehub.wake.WakeRules
import tw.hoonsor.voicehub.wake.WakeSensitivity

class WakeRulesTest {
    @Test fun listensOnlyWhenAllowed() {
        assertTrue(WakeRules.shouldListen(enabled = true, chargingOnly = false, charging = false, assistantOpen = false, inCall = false))
        assertTrue(WakeRules.shouldListen(enabled = true, chargingOnly = true, charging = true, assistantOpen = false, inCall = false))
        assertFalse(WakeRules.shouldListen(enabled = false, chargingOnly = false, charging = true, assistantOpen = false, inCall = false))
        assertFalse(WakeRules.shouldListen(enabled = true, chargingOnly = true, charging = false, assistantOpen = false, inCall = false))
        // 對話畫面自己要用麥克風、通話中都不聽
        assertFalse(WakeRules.shouldListen(enabled = true, chargingOnly = false, charging = true, assistantOpen = true, inCall = false))
        assertFalse(WakeRules.shouldListen(enabled = true, chargingOnly = false, charging = true, assistantOpen = false, inCall = true))
    }

    @Test fun keywordLines() {
        assertEquals("h ēi j iǎ w éi s ī @HEY_JARVIS", WakeRules.keywordLine(WakePreset.HEY_JARVIS))
        assertEquals(2, WakeRules.keywordsFile().trim().lines().size)
    }

    @Test fun defaultsAreSafe() {
        assertEquals(WakePreset.HEY_JARVIS, WakePreset.of(null))
        assertEquals(WakePreset.HEY_JARVIS, WakePreset.of("壞掉的值"))
        assertEquals(WakeSensitivity.MEDIUM, WakeSensitivity.of(null))
        assertTrue(WakeSensitivity.LOW.threshold > WakeSensitivity.HIGH.threshold)
    }

    @Test fun missingTokens() {
        val tokens = WakeRules.parseTokens("<blk> 0\nh 1\nēi 2\nj 3\niǎ 4\nw 5\néi 6\ns 7\n")
        assertEquals(listOf("ī"), WakeRules.missingTokens(WakePreset.HEY_JARVIS, tokens))
    }

    /** LAB 版的 keywords.txt 要跟程式裡的預設一致（引擎載入時讀檔，建立串流時用程式的字串） */
    @Test fun labKeywordsFileMatches() {
        val f = java.io.File("src/lab/assets/kws/keywords.txt").takeIf { it.exists() } ?: java.io.File("app/src/lab/assets/kws/keywords.txt")
        assertEquals(WakeRules.keywordsFile(), f.readText(Charsets.UTF_8))
    }
}
