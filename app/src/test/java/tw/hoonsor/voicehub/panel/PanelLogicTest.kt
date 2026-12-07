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
}
