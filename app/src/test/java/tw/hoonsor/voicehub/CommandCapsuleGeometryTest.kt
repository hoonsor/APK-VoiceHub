package tw.hoonsor.voicehub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tw.hoonsor.voicehub.command.CapsuleGeometry
import tw.hoonsor.voicehub.command.CapsuleGeometry.Box

class CommandCapsuleGeometryTest {

    @Test fun picksTopCenterHole() {
        val side = Box(0, 900, 80, 1000)          // 橫向時側邊的瀏海：top 太大，不算
        val corner = Box(10, 20, 60, 70)          // 同高但偏左
        val center = Box(500, 20, 580, 100)       // 正中間
        assertEquals(center, CapsuleGeometry.pickHole(listOf(side, corner, center), 1080, 150))
    }

    @Test fun picksSmallestTopFirst() {
        val higher = Box(100, 5, 150, 60)
        val center = Box(500, 20, 580, 100)
        assertEquals(higher, CapsuleGeometry.pickHole(listOf(center, higher), 1080, 150))
    }

    @Test fun noHoleWhenEmptyOrTooLow() {
        assertNull(CapsuleGeometry.pickHole(emptyList(), 1080, 150))
        assertNull(CapsuleGeometry.pickHole(listOf(Box(0, 500, 80, 600)), 1080, 150))
        assertNull(CapsuleGeometry.pickHole(listOf(Box(10, 10, 10, 50)), 1080, 150)) // 寬度 0
    }

    @Test fun frameCentersOnHole() {
        val hole = Box(500, 30, 580, 110) // 中心 (540, 70)，高 80
        val f = CapsuleGeometry.frame(1080, 120, hole, dx = 0, dy = 0, minH = 78, holePadV = 24, holeGapPad = 15, belowStatusBar = false)
        assertEquals(540f, f.centerX, 0.01f)
        assertEquals(70f, f.centerY, 0.01f)
        assertEquals(104, f.height)      // max(80 + 24, 78)
        assertEquals(110, f.gap)         // 80 + 2 × 15
        assertEquals(18, f.top)          // 70 − 52
    }

    @Test fun frameUsesMinHeightForSmallHoleAndOffsets() {
        val hole = Box(520, 40, 560, 80)  // 高 40
        val f = CapsuleGeometry.frame(1080, 120, hole, dx = 6, dy = -3, minH = 78, holePadV = 24, holeGapPad = 15, belowStatusBar = false)
        assertEquals(78, f.height)
        assertEquals(546f, f.centerX, 0.01f)
        assertEquals(57f, f.centerY, 0.01f)
    }

    @Test fun frameWithoutCutout() {
        val f = CapsuleGeometry.frame(1080, 120, null, 0, 0, minH = 78, holePadV = 24, holeGapPad = 15, belowStatusBar = false)
        assertEquals(540f, f.centerX, 0.01f)
        assertEquals(60f, f.centerY, 0.01f)
        assertEquals(0, f.gap)
        assertEquals(21, f.top)
    }

    @Test fun frameBelowStatusBarForAppOverlay() {
        val f = CapsuleGeometry.frame(1080, 120, null, 0, 0, minH = 78, holePadV = 24, holeGapPad = 15, belowStatusBar = true)
        assertEquals(120, f.top)
        assertEquals(0, f.gap)
    }

    @Test fun frameTopClampedToZero() {
        val hole = Box(520, 0, 560, 20)
        val f = CapsuleGeometry.frame(1080, 120, hole, 0, 0, minH = 78, holePadV = 24, holeGapPad = 15, belowStatusBar = false)
        assertEquals(0, f.top)
        assertEquals(39f, f.centerY, 0.01f)
    }

    @Test fun capsuleWidthSymmetricAndClamped() {
        // 每側＝max(30, 50) + 10 + 5 = 65 → 100 + 130 = 230
        assertEquals(230f, CapsuleGeometry.capsuleWidth(100, 30f, 50f, 10f, 5f, 0f, 1000f), 0.01f)
        // 太短 → 最小寬
        assertEquals(234f, CapsuleGeometry.capsuleWidth(0, 10f, 10f, 10f, 5f, 234f, 1000f), 0.01f)
        // 太長 → 最大寬
        assertEquals(810f, CapsuleGeometry.capsuleWidth(100, 30f, 2000f, 10f, 5f, 0f, 810f), 0.01f)
    }

    @Test fun windowXCentersAndClamps() {
        assertEquals(440, CapsuleGeometry.windowX(540f, 200, 1080))
        assertEquals(0, CapsuleGeometry.windowX(50f, 200, 1080))
        assertEquals(880, CapsuleGeometry.windowX(1070f, 200, 1080))
    }

    @Test fun textHelpers() {
        assertEquals("找不到這個 APP", CapsuleGeometry.stripPrefix("失敗：找不到這個 APP", "失敗："))
        assertEquals("需要確認", CapsuleGeometry.stripPrefix("沒執行：需要確認", "沒執行："))
        assertEquals("其他文字", CapsuleGeometry.stripPrefix("其他文字", "失敗："))
        assertEquals("", CapsuleGeometry.stripPrefix(null, "失敗："))
        assertEquals("通話中", CapsuleGeometry.pausedLabel("通話中，暫停"))
        assertEquals("已關閉", CapsuleGeometry.pausedLabel("已關閉"))
        assertEquals("", CapsuleGeometry.pausedLabel(null))
        assertEquals("打開手電筒", CapsuleGeometry.successText("開手電筒", "打開手電筒"))
        assertEquals("開手電筒", CapsuleGeometry.successText("開手電筒", "完成"))
        assertEquals("開手電筒", CapsuleGeometry.successText("開手電筒", ""))
    }

    @Test fun sidesHugEachSideSeparately() {
        // 左「? 不是指令」70、右「十五。」40：兩側各自貼合，不再用較寬那側撐兩邊
        val (l, r) = CapsuleGeometry.sides(gap = 30, leftContent = 70f, rightContent = 40f, padOuter = 8f, padInner = 4f, minW = 0f, maxW = 1000f)
        assertEquals(82f, l, 0.01f)
        assertEquals(52f, r, 0.01f)
    }

    @Test fun sidesShrinkWiderSideFirstWhenTooWide() {
        val (l, r) = CapsuleGeometry.sides(gap = 20, leftContent = 40f, rightContent = 400f, padOuter = 8f, padInner = 4f, minW = 0f, maxW = 300f)
        assertEquals(300f, 20 + l + r, 0.01f)
        assertEquals(52f, l, 0.01f)  // 左邊不動
    }

    @Test fun sidesPadEvenlyToMinWidth() {
        val (l, r) = CapsuleGeometry.sides(gap = 0, leftContent = 10f, rightContent = 10f, padOuter = 5f, padInner = 5f, minW = 100f, maxW = 300f)
        assertEquals(50f, l, 0.01f); assertEquals(50f, r, 0.01f)
    }

    @Test fun tallHoleRectBecomesCircleAtBottom() {
        // 從頂端 0 算到 120 的矩形、寬 40：當成底部直徑 40 的圓
        val b = CapsuleGeometry.normalizeHole(CapsuleGeometry.Box(520, 0, 560, 120))
        assertEquals(80, b.top); assertEquals(120, b.bottom)
        // 本來就接近圓的不動
        val c = CapsuleGeometry.Box(520, 30, 560, 72)
        assertEquals(c, CapsuleGeometry.normalizeHole(c))
    }

    @Test fun sidesStayOnScreen() {
        val (l, r) = CapsuleGeometry.sides(gap = 20, leftContent = 40f, rightContent = 400f, padOuter = 8f, padInner = 4f, minW = 0f, maxW = 1000f, maxLeft = 500f, maxRight = 200f)
        assertEquals(52f, l, 0.01f); assertEquals(200f, r, 0.01f)
    }

    // v0.38.1：倬自己設高度與中間空隙時，蓋過依鏡頭孔算的值
    @Test fun frameUsesFixedHeightAndGap() {
        val hole = CapsuleGeometry.Box(520, 20, 560, 60)
        val f = CapsuleGeometry.frame(1080, 120, hole, 0, 0, minH = 78, holePadV = 24, holeGapPad = 15, belowStatusBar = false, height = 80, gapOverride = 30)
        assertEquals(80, f.height)
        assertEquals(30, f.gap)
        assertEquals(40f, f.centerY, 0.01f)
        val auto = CapsuleGeometry.frame(1080, 120, hole, 0, 0, minH = 78, holePadV = 24, holeGapPad = 15, belowStatusBar = false)
        assertEquals(78, auto.height)
        assertEquals(70, auto.gap)
    }

    @Test fun marqueeWaitsScrollsThenStops() {
        assertEquals(0f, CapsuleGeometry.marqueeOffset(100f, 500, 800, 100f), 0.01f)
        assertEquals(50f, CapsuleGeometry.marqueeOffset(100f, 1300, 800, 100f), 0.01f)
        assertEquals(100f, CapsuleGeometry.marqueeOffset(100f, 9000, 800, 100f), 0.01f)
        assertEquals(0f, CapsuleGeometry.marqueeOffset(0f, 9000, 800, 100f), 0.01f)
    }

    @Test fun resultDurationCoversScroll() {
        assertEquals(2500L, CapsuleGeometry.resultDuration(0f, 2500, 800, 100f, 1500))
        // 捲 300px、每秒 100px：0.8 + 3 + 1.5 秒
        assertEquals(5300L, CapsuleGeometry.resultDuration(300f, 2500, 800, 100f, 1500))
    }

    @org.junit.Test
    fun capsuleDefaultsAreTunedValues() {
        val d = tw.hoonsor.voicehub.command.CapsuleStyle()
        org.junit.Assert.assertEquals(28, d.heightDp)
        org.junit.Assert.assertEquals(11f, d.textSp)
        org.junit.Assert.assertEquals(93, d.minWidthDp)
        org.junit.Assert.assertEquals(202, d.maxWidthDp)
        org.junit.Assert.assertEquals(-1, d.gapDp)
        org.junit.Assert.assertEquals(-2, d.dx)
        org.junit.Assert.assertEquals(4, d.dy)
    }
}
