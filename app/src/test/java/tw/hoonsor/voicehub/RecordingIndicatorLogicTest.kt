package tw.hoonsor.voicehub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.indicator.RecordingIndicatorLogic as L

class RecordingIndicatorLogicTest {

    private fun entry(
        startedAt: Long = 1_000_000L, paused: Boolean = false, elapsedMs: Long? = null,
        receivedWall: Long = 1_060_000L, receivedMono: Long = 500_000L, offsetDp: Int = -1,
    ) = L.Entry("tw.hoonsor.ideanote", "訪談", startedAt, offsetDp, paused, elapsedMs, receivedWall, receivedMono)

    // ── state ──
    @Test fun parsesStates() {
        assertEquals(L.State.START, L.parseState("start"))
        assertEquals(L.State.HEARTBEAT, L.parseState(" Heartbeat "))
        assertEquals(L.State.STOP, L.parseState("stop"))
        assertNull(L.parseState("pause"))
        assertNull(L.parseState(null))
    }

    // ── 經過時間 ──
    @Test fun elapsedFromStartedAt() {
        val e = entry()
        // 收到後又過了 5 秒（牆上時間）
        assertEquals(65_000L, L.elapsedMs(e, nowWall = 1_065_000L, nowMono = 505_000L))
    }

    @Test fun elapsedFromStartedAtFreezesWhenPaused() {
        val e = entry(paused = true)
        assertEquals(60_000L, L.elapsedMs(e, nowWall = 1_090_000L, nowMono = 530_000L))
    }

    @Test fun elapsedMsTakesPriorityAndKeepsRunning() {
        // 暫停過所以 elapsedMs 比 now-startedAt 小；以 elapsedMs 為準，再加收到後經過的毫秒（用單調時鐘）
        val e = entry(elapsedMs = 42_000L)
        assertEquals(49_000L, L.elapsedMs(e, nowWall = 9_999_999L, nowMono = 507_000L))
    }

    @Test fun elapsedMsPausedStaysPut() {
        val e = entry(elapsedMs = 42_000L, paused = true)
        assertEquals(42_000L, L.elapsedMs(e, nowWall = 9_999_999L, nowMono = 600_000L))
    }

    @Test fun elapsedNeverNegative() {
        assertEquals(0L, L.elapsedMs(entry(startedAt = 2_000_000L), nowWall = 1_000_000L, nowMono = 500_000L))
        assertEquals(0L, L.elapsedMs(entry(startedAt = 0L), nowWall = 1_000_000L, nowMono = 500_000L))
        // 單調時鐘倒退（不該發生）也不會減少
        assertEquals(42_000L, L.elapsedMs(entry(elapsedMs = 42_000L), nowWall = 0L, nowMono = 100L))
    }

    @Test fun formatsElapsed() {
        assertEquals("0:00", L.formatElapsed(0))
        assertEquals("0:00", L.formatElapsed(-5_000))
        assertEquals("0:09", L.formatElapsed(9_999))
        assertEquals("1:05", L.formatElapsed(65_000))
        assertEquals("59:59", L.formatElapsed(3_599_000))
        assertEquals("1:00:00", L.formatElapsed(3_600_000))
        assertEquals("2:03:04", L.formatElapsed((2 * 3600 + 3 * 60 + 4) * 1000L))
    }

    @Test fun widthTemplateOnlyDependsOnDigitCount() {
        assertEquals("0:00", L.widthTemplate("9:59"))
        assertEquals("00:00", L.widthTemplate("10:00"))
        assertEquals(L.widthTemplate("12:34"), L.widthTemplate("59:59"))
    }

    // ── 逾時 ──
    @Test fun timeoutAfter35Seconds() {
        assertFalse(L.isTimedOut(lastMono = 0L, nowMono = 34_999L))
        assertTrue(L.isTimedOut(lastMono = 0L, nowMono = 35_000L))
    }

    // ── 位置 ──
    @Test fun topUsesFrameUnlessCommandCapsuleOverlaps() {
        // 指令膠囊沒顯示：和鏡頭同高
        assertEquals(12, L.top(12, 80, 6, left = 30, width = 200, commandSpan = null, marginPx = 8))
        // 指令膠囊在中間（400..700）、錄音膠囊在左邊（30..230）：不重疊，維持同高（倬 2026-12-17 回報）
        assertEquals(12, L.top(12, 80, 6, left = 30, width = 200, commandSpan = 400..700, marginPx = 8))
        // 重疊：讓位到狀態列下方
        assertEquals(86, L.top(12, 80, 6, left = 300, width = 200, commandSpan = 400..700, marginPx = 8))
        // 只差間距以內也算重疊（右緣 395＋8 > 400）
        assertEquals(86, L.top(12, 80, 6, left = 195, width = 200, commandSpan = 400..700, marginPx = 8))
        // 在指令膠囊右邊
        assertEquals(12, L.top(12, 80, 6, left = 720, width = 200, commandSpan = 400..700, marginPx = 8))
    }

    @Test fun autoLeftOfHole() {
        // 孔左緣 500，間距 6px*3 = 18（密度 3）→ 右緣 482，寬 200 → 左緣 282
        assertEquals(listOf(282), L.lefts(listOf(200), listOf(-1), 3f, 1080, holeLeft = 500, holeMarginPx = 18, stackGapPx = 18))
    }

    @Test fun autoWithoutHoleCentersAtQuarter() {
        // 1080 / 4 = 270，寬 200 → 170
        assertEquals(listOf(170), L.lefts(listOf(200), listOf(-1), 3f, 1080, holeLeft = null, holeMarginPx = 18, stackGapPx = 18))
    }

    @Test fun explicitOffsetInDp() {
        assertEquals(listOf(60), L.lefts(listOf(200), listOf(20), 3f, 1080, holeLeft = 500, holeMarginPx = 18, stackGapPx = 18))
    }

    @Test fun multipleAutoCapsulesStackLeftward() {
        val l = L.lefts(listOf(200, 150), listOf(-1, -1), 3f, 1080, holeLeft = 500, holeMarginPx = 18, stackGapPx = 18)
        assertEquals(282, l[0])
        assertEquals(282 - 18 - 150, l[1])
    }

    @Test fun clampedInsideScreen() {
        // 太靠左：夾到 0；offset 太大：夾到螢幕寬−膠囊寬
        assertEquals(listOf(0), L.lefts(listOf(200), listOf(-1), 3f, 1080, holeLeft = 100, holeMarginPx = 18, stackGapPx = 18))
        assertEquals(listOf(880), L.lefts(listOf(200), listOf(1000), 3f, 1080, holeLeft = 500, holeMarginPx = 18, stackGapPx = 18))
    }

    @Test fun shortSourceName() {
        assertEquals("ideanote.lab", L.shortSource("tw.hoonsor.ideanote.lab"))
        assertEquals("com.example", L.shortSource("com.example"))
    }
}
