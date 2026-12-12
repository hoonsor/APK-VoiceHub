package tw.hoonsor.voicehub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.voice.VolumeBinding
import tw.hoonsor.voicehub.voice.VolumeBindings
import tw.hoonsor.voicehub.voice.VolumeGestureDispatcher
import tw.hoonsor.voicehub.voice.VolumePattern
import tw.hoonsor.voicehub.voice.VolumePatterns
import tw.hoonsor.voicehub.voice.VolumeSpeed

/** 自訂音量鍵按法（倬 2026-12-12）：代碼、重複檢查、短按法是長按法開頭時等一下再執行 */
class VolumeCustomPatternTest {
    private val udud = listOf(1, -1, 1, -1)

    private fun dispatcher(vararg e: Pair<String, List<Int>>) = VolumeGestureDispatcher.ofSteps(e.toList(), VolumeSpeed.FAST)

    private fun press(d: VolumeGestureDispatcher<String>, dirs: List<Int>, stepMs: Long = 300, start: Int = 5): List<String?> {
        var v = start
        return dirs.mapIndexed { i, dir -> d.feed(v, v + dir, i * stepMs).also { v += dir }?.key }
    }

    @Test fun keysRoundTrip() {
        assertEquals("SEQ:+-+-", VolumePatterns.keyOf(udud))
        assertEquals(udud, VolumePatterns.stepsOf("SEQ:+-+-"))
        // 等於內建按法時存成內建名稱
        assertEquals("UP_DOWN_UP", VolumePatterns.keyOf(listOf(1, -1, 1)))
        assertEquals(listOf(1, 1, -1, -1), VolumePatterns.stepsOf("UP2_DOWN2"))
        assertEquals("加、減、加、減", VolumePatterns.label("SEQ:+-+-"))
        assertEquals("加減加減", VolumePatterns.short("SEQ:+-+-"))
        assertEquals("連按加 3 下", VolumePatterns.label("UP3"))
        assertTrue(VolumePatterns.isCustom("SEQ:+-+-"))
        assertTrue(!VolumePatterns.isCustom("UP3"))
        // 太短、太長、怪字元都不認
        assertNull(VolumePatterns.stepsOf("SEQ:+-"))
        assertNull(VolumePatterns.stepsOf("SEQ:+-+-+-+"))
        assertNull(VolumePatterns.stepsOf("SEQ:+x+"))
        assertNull(VolumePatterns.stepsOf("SEQ:"))
        assertNull(VolumePatterns.stepsOf(null))
    }

    @Test fun shortPatternWaitsThenFires() {
        // 加減加（叫出）與 加減加減（自訂）：按完 加減加 先等，1 秒內沒再按才執行
        val d = dispatcher("assistant" to listOf(1, -1, 1), "custom" to udud)
        assertTrue(press(d, listOf(1, -1, 1)).all { it == null })
        assertEquals(600L + d.settleMs, d.pendingDeadline)
        assertEquals("assistant", d.pendingMatch?.key)
        assertNull(d.timeout(600 + d.settleMs - 1))
        val m = d.timeout(600 + d.settleMs)
        assertEquals("assistant", m?.key)
        assertEquals(5, m?.original)
        assertNull(d.pendingDeadline)
    }

    @Test fun longerPatternWinsWhenPressedInTime() {
        val d = dispatcher("assistant" to listOf(1, -1, 1), "custom" to udud)
        val r = press(d, udud)
        assertEquals(listOf(null, null, null, "custom"), r)
        // 已經執行過，等待清掉了：之後的 timeout 不會再觸發叫出
        assertNull(d.timeout(10_000))
    }

    @Test fun lateTimerStillFiresPendingBeforeNextPress() {
        // 計時器晚到：等待已過期才來的下一下，先交出等著的那一組，這一下算新的開始
        val d = dispatcher("assistant" to listOf(1, -1, 1), "custom" to udud)
        press(d, listOf(1, -1, 1))
        val m = d.feed(6, 5, 600 + d.settleMs + 50)
        assertEquals("assistant", m?.key)
        assertNull(d.pendingMatch)
    }

    @Test fun wrongContinuationCancelsPending() {
        // 加減加 之後又按 加：不是 加減加減，兩組都不執行
        val d = dispatcher("assistant" to listOf(1, -1, 1), "custom" to udud)
        assertTrue(press(d, listOf(1, -1, 1, 1)).all { it == null })
        assertNull(d.pendingMatch)
        assertNull(d.timeout(10_000))
    }

    @Test fun noWaitWhenNothingLonger() {
        // 沒有更長的按法以它開頭：照舊馬上執行
        val d = dispatcher("assistant" to listOf(1, -1, 1), "quick" to listOf(1, 1, -1, -1))
        assertEquals(listOf(null, null, "assistant"), press(d, listOf(1, -1, 1)))
        assertNull(d.pendingDeadline)
    }

    @Test fun suffixPatternResolvedToLongest() {
        // 減加減 是 加減加減 的結尾：按完整的 加減加減 取最長的那組
        val d = dispatcher("dud" to listOf(-1, 1, -1), "custom" to udud)
        assertEquals("custom", press(d, udud).last())
        val d2 = dispatcher("dud" to listOf(-1, 1, -1), "custom" to udud)
        assertEquals("dud", press(d2, listOf(-1, 1, -1)).last())
    }

    @Test fun slowSpeedWaitsLonger() {
        val d = VolumeGestureDispatcher.ofSteps(listOf("a" to listOf(1, -1, 1), "b" to udud), VolumeSpeed.SLOW)
        assertEquals(2600L, d.settleMs)
        assertEquals(1000L, VolumeGestureDispatcher.settleFor(VolumeSpeed.FAST.gapMs))
    }

    @Test fun conflictComparesStepsAcrossBuiltinAndCustom() {
        val b = VolumeBinding("c", "SEQ:+-+-", "tw.hoonsor.voicehub", "command_mode_on", appLabel = "語音總控", actionTitle = "開啟指令模式")
        val list = listOf(b)
        assertNotNull(VolumeBindings.conflict("SEQ:+-+-", "UP_DOWN_UP", list, null))
        assertNull(VolumeBindings.conflict("SEQ:+-+-", "UP_DOWN_UP", list, "c"))
        // 自訂成跟叫出語音總控一樣（加減加）也擋
        assertNotNull(VolumeBindings.conflict("SEQ:+-+", "UP_DOWN_UP", emptyList(), null))
        assertNotNull(VolumeBindings.conflict("SEQ:+-", "UP_DOWN_UP", emptyList(), null))
        assertEquals(b, VolumeBindings.takenBy("SEQ:+-+-", list))
        // 自訂按法能存能讀
        assertEquals("SEQ:+-+-", VolumeBindings.parse(VolumeBindings.serialize(list)).single().pattern)
        // 開頭關係：加減加 會被 加減加減 延後
        assertEquals(listOf("SEQ:+-+-"), VolumePatterns.extendedBy("UP_DOWN_UP", listOf("SEQ:+-+-", "UP3")))
        assertTrue(VolumePatterns.extendedBy("SEQ:+-+-", listOf("UP_DOWN_UP")).isEmpty())
        assertEquals(VolumePattern.UP_DOWN_UP.steps, VolumePatterns.stepsOf("UP_DOWN_UP"))
    }

    @Test
    fun commandModeActionsCanBeBound() {
        // 倬 2026-12-12：音量鍵快捷動作要能綁「開啟指令模式」
        val ex = tw.hoonsor.voicehub.voice.VolumeBindings.EXCLUDED_ACTIONS
        listOf("command_mode_on", "command_mode_off", "command_mode_toggle").forEach { org.junit.Assert.assertFalse(it, it in ex) }
        org.junit.Assert.assertTrue("assistant_listen" in ex)
    }
}
