package tw.hoonsor.voicehub.panel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.panel.PanelLogic.Arm
import tw.hoonsor.voicehub.panel.PanelLogic.Decision
import tw.hoonsor.voicehub.panel.PanelLogic.Followup
import tw.hoonsor.voicehub.panel.PanelLogic.Pos

class PanelLogicTest {
    @Test fun clampKeepsInside() {
        // 螢幕 1080×2400，面板 400×300
        assertEquals(Pos(100, 200), PanelLogic.clamp(100, 200, 400, 300, 1080, 2400))
        assertEquals(Pos(0, 0), PanelLogic.clamp(-50, -80, 400, 300, 1080, 2400))
        assertEquals(Pos(680, 2100), PanelLogic.clamp(5000, 9000, 400, 300, 1080, 2400))
        // 留邊
        assertEquals(Pos(8, 8), PanelLogic.clamp(0, 0, 400, 300, 1080, 2400, margin = 8))
        assertEquals(Pos(672, 2092), PanelLogic.clamp(5000, 9000, 400, 300, 1080, 2400, margin = 8))
    }

    @Test fun clampWhenPanelBiggerThanScreen() {
        // 橫向螢幕高度不夠：貼齊上方，不會出現負的上限
        assertEquals(Pos(8, 8), PanelLogic.clamp(300, 300, 1200, 900, 1080, 800, margin = 8))
    }

    @Test fun defaultPosIsTopCenter() {
        assertEquals(Pos(340, 120), PanelLogic.defaultPos(400, 300, 1080, 2400, top = 120))
    }

    @Test fun titleText() {
        assertEquals("全部 · 第 1/3 頁", PanelLogic.title("", 0, 3))
        assertEquals("工作 · 第 2/2 頁", PanelLogic.title("工作", 1, 2))
        // 頁碼超出範圍夾回
        assertEquals("全部 · 第 1/1 頁", PanelLogic.title("", 5, 0))
    }

    @Test fun groupCycle() {
        val gs = listOf("工作", "家裡")
        assertEquals("工作", PanelLogic.nextGroup("", gs))
        assertEquals("家裡", PanelLogic.nextGroup("工作", gs))
        assertEquals("", PanelLogic.nextGroup("家裡", gs))
        assertEquals("", PanelLogic.nextGroup("", emptyList()))
        // 已刪除的群組回到全部
        assertEquals("", PanelLogic.nextGroup("舊群組", gs))
    }

    @Test fun resolveGroup() {
        val gs = listOf("工作", "家裡")
        // 第一次開：用設定的群組
        assertEquals("工作", PanelLogic.resolveGroup(null, null, "工作", gs))
        // 沿用上次切到的群組
        assertEquals("家裡", PanelLogic.resolveGroup("家裡", "", "", gs))
        // 設定改了：跟著設定
        assertEquals("工作", PanelLogic.resolveGroup("家裡", "", "工作", gs))
        // 上次的群組被刪了：回到設定的群組
        assertEquals("", PanelLogic.resolveGroup("舊群組", "", "", gs))
        // 設定的群組也不存在：回全部
        assertEquals("", PanelLogic.resolveGroup(null, null, "不存在", gs))
    }

    @Test fun tapVsDrag() {
        assertTrue(PanelLogic.isTap(3f, 4f, 8))
        assertTrue(PanelLogic.isTap(0f, 8f, 8))
        assertFalse(PanelLogic.isTap(6f, 6f, 8))
        assertFalse(PanelLogic.isTap(-20f, 0f, 8))
    }

    @Test fun swipe() {
        assertEquals(1, PanelLogic.swipeDelta(-120f, 10f, 60))
        assertEquals(-1, PanelLogic.swipeDelta(120f, -10f, 60))
        assertEquals(0, PanelLogic.swipeDelta(40f, 0f, 60))
        assertEquals(0, PanelLogic.swipeDelta(80f, 120f, 60))
    }

    @Test fun normalActionExecutesDirectly() {
        assertEquals(Decision.EXECUTE, PanelLogic.decide(false, null, "a", 1_000))
    }

    @Test fun destructiveNeedsSecondPressWithinWindow() {
        assertEquals(Decision.ARM, PanelLogic.decide(true, null, "a", 1_000))
        val arm = Arm("a", 1_000)
        assertEquals(Decision.EXECUTE_CONFIRMED, PanelLogic.decide(true, arm, "a", 2_500))
        assertEquals(Decision.EXECUTE_CONFIRMED, PanelLogic.decide(true, arm, "a", 4_000)) // 剛好 3 秒
        // 超過 3 秒：重新要求確認
        assertEquals(Decision.ARM, PanelLogic.decide(true, arm, "a", 4_001))
        // 按到別顆：那顆自己要確認
        assertEquals(Decision.ARM, PanelLogic.decide(true, arm, "b", 2_000))
        assertEquals(Decision.EXECUTE, PanelLogic.decide(false, arm, "b", 2_000))
        // 時鐘倒退（不該發生）不算確認
        assertFalse(PanelLogic.isArmed(arm, "a", 500))
    }

    @Test fun needsConfirmationFollowup() {
        assertEquals(Followup.RETRY_WITH_TOKEN, PanelLogic.onNeedsConfirmation(true, null, "tok"))
        assertEquals(Followup.ASK_AGAIN, PanelLogic.onNeedsConfirmation(false, null, "tok"))
        assertEquals(Followup.FAIL, PanelLogic.onNeedsConfirmation(true, null, ""))
        assertEquals(Followup.FAIL, PanelLogic.onNeedsConfirmation(true, "tok", "tok2"))
    }

    @Test fun resultTexts() {
        assertEquals("已開啟手電筒", PanelLogic.resultText(true, "手電筒", "已開啟手電筒", null, null))
        assertEquals("手電筒 完成", PanelLogic.resultText(true, "手電筒", " ", null, null))
        assertEquals("找不到 APP", PanelLogic.resultText(false, "記帳", null, "找不到 APP", "NOT_FOUND"))
        assertEquals("記帳 失敗（UNAVAILABLE）", PanelLogic.resultText(false, "記帳", null, "", "UNAVAILABLE"))
        assertEquals("再按一次確認：刪除", PanelLogic.confirmText("刪除"))
    }
    @Test fun resize() {
        assertEquals(64, PanelLogic.snapSize(63f))
        assertEquals(40, PanelLogic.snapSize(10f))
        assertEquals(128, PanelLogic.snapSize(500f))
        // 3 欄 × 2 列：往右下拖 30dp、30dp → 每格 +12.5 → 76
        assertEquals(76, PanelLogic.resizeByDrag(64, 30f, 30f, 3, 2))
        // 往左上拖縮小
        assertEquals(52, PanelLogic.resizeByDrag(64, -30f, -30f, 3, 2))
        // 1 × 6 直式：往下拖 60dp → 每格 +5（高度方向 10，寬度 0）→ 68
        assertEquals(68, PanelLogic.resizeByDrag(64, 0f, 60f, 1, 6))
        assertEquals(96, PanelLogic.resizeByPinch(64, 1.5f))
        assertEquals(64, PanelLogic.resizeByPinch(64, Float.NaN))
        assertEquals(40, PanelLogic.resizeByPinch(64, 0.2f))
        // 右下角把手
        assertTrue(PanelLogic.inGrip(390f, 290f, 400, 300, 26))
        assertFalse(PanelLogic.inGrip(300f, 290f, 400, 300, 26))
        assertFalse(PanelLogic.inGrip(390f, 200f, 400, 300, 26))
        assertEquals("按鈕大小 72dp", PanelLogic.sizeText(72))
    }

    @Test fun edgesAndCols() {
        // 面板 400×300、標題列 40px、邊框區 20px、右下角把手 26px
        assertEquals(PanelLogic.Zone.GRIP, PanelLogic.zoneAt(390f, 290f, 400, 300, 26, 20, 40))
        assertEquals(PanelLogic.Zone.LEFT, PanelLogic.zoneAt(10f, 150f, 400, 300, 26, 20, 40))
        assertEquals(PanelLogic.Zone.RIGHT, PanelLogic.zoneAt(390f, 150f, 400, 300, 26, 20, 40))
        // 標題列（含左右兩端的 ◀ ✕）＝拖曳移動視窗
        assertEquals(PanelLogic.Zone.MOVE, PanelLogic.zoneAt(10f, 20f, 400, 300, 26, 20, 40))
        assertEquals(PanelLogic.Zone.MOVE, PanelLogic.zoneAt(395f, 5f, 400, 300, 26, 20, 40))
        assertEquals(PanelLogic.Zone.NONE, PanelLogic.zoneAt(200f, 150f, 400, 300, 26, 20, 40))
        // 下緣＝調列數；左下角算左邊框；面板外面不算
        assertEquals(PanelLogic.Zone.BOTTOM, PanelLogic.zoneAt(200f, 290f, 400, 300, 26, 20, 40))
        assertEquals(PanelLogic.Zone.LEFT, PanelLogic.zoneAt(10f, 290f, 400, 300, 26, 20, 40))
        assertEquals(PanelLogic.Zone.NONE, PanelLogic.zoneAt(200f, 301f, 400, 300, 26, 20, 40))
        assertEquals(PanelLogic.Zone.NONE, PanelLogic.zoneAt(-1f, 20f, 400, 300, 26, 20, 40))
        // 一格 70dp：拖過半格（>35）才加一欄
        assertEquals(3, PanelLogic.colsByDrag(3, 30f, 70f, fromLeft = false, maxCols = 6))
        assertEquals(4, PanelLogic.colsByDrag(3, 40f, 70f, fromLeft = false, maxCols = 6))
        assertEquals(2, PanelLogic.colsByDrag(3, -40f, 70f, fromLeft = false, maxCols = 6))
        // 左邊框往左拖＝加欄
        assertEquals(5, PanelLogic.colsByDrag(3, -140f, 70f, fromLeft = true, maxCols = 6))
        assertEquals(1, PanelLogic.colsByDrag(3, 999f, 70f, fromLeft = true, maxCols = 6))
        assertEquals(4, PanelLogic.colsByDrag(3, 999f, 70f, fromLeft = false, maxCols = 4))
        assertEquals(3, PanelLogic.colsByDrag(3, Float.NaN, 70f, fromLeft = false, maxCols = 6))
        // 寬 400dp 的螢幕、64dp 按鈕：(400-40)/70 = 5 欄
        assertEquals(5, PanelLogic.maxColsFor(400f, 64, 6f, 40f))
        assertEquals(1, PanelLogic.maxColsFor(50f, 128, 6f, 40f))
        assertEquals("一頁 4 欄 × 2 列", PanelLogic.colsText(4, 2))
    }

    @Test fun dragDirectionPerZone() {
        val slop = 8
        // 沒超過 touchSlop：只是點一下，不開始拖
        assertEquals(false, PanelLogic.dragStarts(PanelLogic.Zone.MOVE, 3f, 3f, slop))
        // 標題列、右下角：任何方向都算
        assertEquals(true, PanelLogic.dragStarts(PanelLogic.Zone.MOVE, 0f, 20f, slop))
        assertEquals(true, PanelLogic.dragStarts(PanelLogic.Zone.GRIP, 20f, 0f, slop))
        // 左右邊框要水平、下邊框要垂直
        assertEquals(true, PanelLogic.dragStarts(PanelLogic.Zone.LEFT, 20f, 5f, slop))
        assertEquals(false, PanelLogic.dragStarts(PanelLogic.Zone.RIGHT, 5f, 20f, slop))
        assertEquals(true, PanelLogic.dragStarts(PanelLogic.Zone.BOTTOM, 5f, 20f, slop))
        assertEquals(false, PanelLogic.dragStarts(PanelLogic.Zone.BOTTOM, 20f, 5f, slop))
        assertEquals(false, PanelLogic.dragStarts(PanelLogic.Zone.NONE, 50f, 50f, slop))
        // 下邊框往下拖過半格加一列、往上減一列
        assertEquals(3, PanelLogic.colsByDrag(2, 40f, 70f, fromLeft = false, maxCols = 6))
        assertEquals(1, PanelLogic.colsByDrag(2, -40f, 70f, fromLeft = false, maxCols = 6))
    }

    @Test fun titleFitsWidth() {
        val m: (String) -> Float = { it.length * 10f } // 每字 10px
        assertEquals("全部 · 第 1/3 頁", PanelLogic.fitTitle("", 0, 3, 200f, m))
        assertEquals("遊戲 2/3", PanelLogic.fitTitle("遊戲", 1, 3, 80f, m))
        assertEquals("2/3", PanelLogic.fitTitle("遊戲", 1, 3, 40f, m))
        assertEquals("", PanelLogic.fitTitle("遊戲", 1, 3, 20f, m))
        // 只有一頁：放不下全名就只顯示群組，再放不下就空白
        assertEquals("遊戲", PanelLogic.fitTitle("遊戲", 0, 1, 40f, m))
        assertEquals("", PanelLogic.fitTitle("遊戲", 0, 1, 10f, m))
        assertEquals("", PanelLogic.fitTitle("", 0, 1, 0f, m))
    }
}
