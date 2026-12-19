package tw.hoonsor.voicehub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.agent.Orchestrator.CommandOutcome
import tw.hoonsor.voicehub.command.CommandAutoOff
import tw.hoonsor.voicehub.command.CommandAutoOff.NEVER

class CommandAutoOffTest {
    private val min = 60_000L
    private val idle = 1 * min
    private val ext = 3 * min

    @Test fun startGivesOneMinute() {
        assertEquals(1_000 + idle, CommandAutoOff.onStart(0, 1_000, idle))
    }

    @Test fun commandAt45sClosesAt3m45s() {
        val start = CommandAutoOff.onStart(0, 0, idle)
        val after = CommandAutoOff.onCommand(start, 45_000, idle, ext)
        assertEquals(3 * min + 45_000, after)
    }

    @Test fun laterCommandsKeepExtending() {
        var d = CommandAutoOff.onStart(0, 0, idle)
        d = CommandAutoOff.onCommand(d, 45_000, idle, ext)
        d = CommandAutoOff.onCommand(d, 3 * min, idle, ext)
        assertEquals(6 * min, d)
    }

    @Test fun shortExtendNeverShortensDeadline() {
        val d = CommandAutoOff.onStart(0, 0, 10 * min)
        assertEquals(10 * min, CommandAutoOff.onCommand(d, 5_000, 10 * min, 1 * min))
    }

    @Test fun zeroIdleMeansNever() {
        assertEquals(NEVER, CommandAutoOff.onStart(0, 0, 0))
        assertEquals(NEVER, CommandAutoOff.onCommand(NEVER, 10, 0, ext))
        assertEquals(NEVER, CommandAutoOff.onSettingsChanged(10, 0))
    }

    @Test fun resumeFromPauseGivesAtLeastIdle() {
        // 開 0 秒、期限 60 秒；對話畫面開到 5 分鐘才回來 → 至少再 1 分鐘
        assertEquals(6 * min, CommandAutoOff.onStart(idle, 5 * min, idle))
        // 期限還很遠就不縮
        assertEquals(4 * min, CommandAutoOff.onStart(4 * min, 30_000, idle))
    }

    @Test fun switchingFromNeverToMinuteRestarts() {
        assertEquals(10 + idle, CommandAutoOff.onSettingsChanged(10, idle))
        assertEquals(20 + idle, CommandAutoOff.onStart(NEVER, 20, idle))
    }

    @Test fun onlySuccessfulCommandsCount() {
        assertFalse(CommandAutoOff.counts(CommandOutcome.Ignored))
        assertTrue(CommandAutoOff.counts(CommandOutcome.Done("ok")))
        assertFalse(CommandAutoOff.counts(CommandOutcome.Failed("x")))
        assertFalse(CommandAutoOff.counts(CommandOutcome.Blocked("y")))
    }

    @Test fun labels() {
        assertEquals("不自動關閉", CommandAutoOff.label(0))
        assertEquals("3 分鐘", CommandAutoOff.label(3))
    }
}
