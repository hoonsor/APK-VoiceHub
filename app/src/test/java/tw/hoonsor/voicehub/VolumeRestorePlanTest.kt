package tw.hoonsor.voicehub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.voice.VolumeRestorePlan
import tw.hoonsor.voicehub.voice.VolumeRestorePlan.Verify

/** 手勢成功後還原音量的時機：重現手機 Log「加減加 從 49 開始，按完還是 59」 */
class VolumeRestorePlanTest {
    /** 模擬 ColorOS：按鍵放開才改音量 */
    @Test fun waitsForKeyUpBeforeRestoring() {
        val p = VolumeRestorePlan()
        // 第三下按下去就比對成功（音量還沒變）
        p.keyDown()
        val first = p.start(49)
        assertEquals("按著時不能照舊 0.25 秒就還原，要等放開", p.maxWaitMs, first)
        // 放開 → 系統這時才把 49 改成 59 → 等 afterUpMs 再還原
        assertEquals(p.afterUpMs, p.keyUp())
        assertEquals(49, p.apply(current = 59))
        assertEquals(Verify.DONE, p.verify(current = 49))
        assertNull(p.target)
    }

    @Test fun broadcastPathUsesShortDelay() {
        val p = VolumeRestorePlan()
        assertEquals(p.noKeyMs, p.start(80))
        assertNull("沒有按鍵就沒有放開事件", p.keyUp())
        assertEquals(80, p.apply(current = 70))
        assertEquals(Verify.DONE, p.verify(current = 80))
    }

    /** 還原後又被系統蓋掉（最後一下晚到）：再設，最多 maxTries 次 */
    @Test fun retriesWhenOverwrittenThenGivesUp() {
        val p = VolumeRestorePlan(maxTries = 3)
        p.start(99)
        assertEquals(99, p.apply(current = 79))
        assertEquals(Verify.RETRY, p.verify(current = 69))
        assertEquals(99, p.apply(current = 69))
        assertEquals(Verify.RETRY, p.verify(current = 59))
        assertEquals(99, p.apply(current = 59))
        assertEquals(Verify.GAVE_UP, p.verify(current = 59))
        assertNull(p.target)
    }

    /** 已經還原、使用者又按：是他要調音量，不再補設 */
    @Test fun newPressAfterRestoreCancels() {
        val p = VolumeRestorePlan()
        p.start(50)
        assertEquals(50, p.apply(current = 40))
        assertTrue(p.keyDown())
        assertEquals(Verify.NONE, p.verify(current = 40))
        assertNull(p.keyUp())
    }

    /** 還沒還原前多按幾下（例如按太快）：還是要還原，放開後照樣排還原 */
    @Test fun pressBeforeRestoreKeepsTarget() {
        val p = VolumeRestorePlan()
        p.keyDown()
        p.start(30)
        p.keyUp()
        assertFalse(p.keyDown())
        assertEquals(p.afterUpMs, p.keyUp())
        assertEquals(30, p.apply(current = 10))
    }

    /** 「加加減減」本來就回到原音量：不用設，也算完成 */
    @Test fun netZeroPatternNeedsNoSet() {
        val p = VolumeRestorePlan()
        p.start(60)
        assertNull(p.apply(current = 60))
        assertEquals(Verify.DONE, p.verify(current = 60))
    }
}
