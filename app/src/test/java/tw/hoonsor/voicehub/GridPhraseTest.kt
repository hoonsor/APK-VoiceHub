package tw.hoonsor.voicehub

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.agent.FastPath
import tw.hoonsor.voicehub.agent.GridPhrase

/** 方格點擊句型：不問 AI、離線也能用 */
class GridPhraseTest {
    private fun action(s: String) = GridPhrase.match(s)?.action
    private fun params(s: String) = GridPhrase.match(s)!!.params

    @Test fun showAndHide() {
        assertEquals("grid_show", action("開啟點擊功能"))
        assertEquals("grid_show", action("打開方格"))
        assertEquals("grid_show", action("把方格叫出來"))
        assertEquals("grid_show", action("開啟點擊功能。"))
        assertEquals("grid_hide", action("關閉點擊功能"))
        assertEquals("grid_hide", action("收起方格"))
        assertEquals("grid_hide", action("方格不用了"))
        assertEquals("grid_hide", action("把方格關掉"))
    }

    @Test fun tapBlockAndCell() {
        val p = params("點擊 5 之 9")
        assertEquals("grid_tap", action("點擊 5 之 9"))
        assertEquals(5, p.getInt("block"))
        assertEquals(9, p.getInt("cell"))
        assertFalse(p.has("longPress"))
        assertFalse(p.has("count"))
        assertEquals(12, params("點擊十二之三").getInt("block"))
        assertEquals(3, params("點擊十二之三").getInt("cell"))
        // 語音辨識常把「之」寫成同音字
        assertEquals(9, params("點擊五隻九").getInt("cell"))
        assertEquals(9, params("點五知九").getInt("cell"))
        // 只說區塊＝點區塊中央
        val center = params("點 12")
        assertEquals(12, center.getInt("block"))
        assertFalse(center.has("cell"))
    }

    @Test fun longPressAndCount() {
        assertTrue(params("長按 3 之 5").getBoolean("longPress"))
        assertTrue(params("點 3 之 5 長按").getBoolean("longPress"))
        assertEquals(3, params("點 5 之 9 連點 3 下").getInt("count"))
        assertEquals(3, params("連點三下 5 之 9").getInt("count"))
        assertEquals(9, params("連點三下 5 之 9").getInt("cell"))
    }

    @Test fun swipeAndRepeat() {
        val p = params("從 5 之 9 滑到 13 之 2")
        assertEquals("grid_swipe", action("從 5 之 9 滑到 13 之 2"))
        assertEquals(5, p.getInt("fromBlock"))
        assertEquals(9, p.getInt("fromCell"))
        assertEquals(13, p.getInt("toBlock"))
        assertEquals(2, p.getInt("toCell"))
        val q = params("4 滑到 8")
        assertFalse(q.has("fromCell"))
        assertEquals(8, q.getInt("toBlock"))
        assertEquals("grid_repeat", action("再點一次"))
        assertEquals("grid_repeat", action("再按一次"))
    }

    @Test fun notGrid() {
        // 小格只有 1～9、區塊最多 99
        assertNull(GridPhrase.match("點擊 5 之 10"))
        assertNull(GridPhrase.match("點 0"))
        assertNull(GridPhrase.match("點 100"))
        assertNull(GridPhrase.match("連點 50 下 5"))
        // 一般句子不能被吃掉
        assertNull(GridPhrase.match("五點叫我"))
        assertNull(GridPhrase.match("打開手電筒"))
        assertNull(GridPhrase.match("開啟手勢精靈"))
        assertNull(GridPhrase.match("點餐"))
        assertNull(GridPhrase.match("按讚"))
        assertNull(GridPhrase.match("下午三點開會"))
        assertNull(GridPhrase.match("點擊 5 之 9 然後打開 LINE"))
        // 方格句型交給 GridPhrase，FastPath 原本會把「開啟點擊功能」當成開 APP
        assertEquals("app_open", FastPath.match("開啟點擊功能")?.action)
    }

    @Test fun showKeepsListeningTapCloses() {
        // 倬實測（2026-11-30）：叫出方格後對話視窗就收起、不再聽，接著說的「點擊 23 之 1」沒被收到
        val leaves = JSONObject().put("leavesApp", true)
        assertTrue(GridPhrase.waitsNext("grid_show", true, leaves))
        assertFalse(GridPhrase.waitsNext("grid_show", false, null))
        assertFalse(GridPhrase.waitsNext("grid_tap", true, leaves))
        assertFalse(GridPhrase.waitsNext("grid_swipe", true, leaves))
        assertTrue(GridPhrase.waitsNext("other_action", true, JSONObject().put("expectsAnswer", true)))
        assertFalse(GridPhrase.waitsNext("other_action", true, null))
    }

    @Test fun tapTwentyThreeOfOne() {
        for (s in listOf("點擊 23 之 1", "點擊23之1。", "點擊二十三之一", "點擊 23 支 1", "點擊二十三隻一")) {
            val p = GridPhrase.match(s)
            assertEquals(s, "grid_tap", p?.action)
            assertEquals(s, 23, p!!.params.getInt("block"))
            assertEquals(s, 1, p.params.getInt("cell"))
        }
    }

    @Test fun delayedTapClosesDialogFirst() {
        // 倬實測（2026-11-30）＋模擬器：手勢精靈 0.6 秒後點，對話視窗卻等唸完才收，點到的是對話視窗
        assertTrue(GridPhrase.closesNow(true, JSONObject().put("delayMs", 600).put("leavesApp", true)))
        assertFalse(GridPhrase.closesNow(false, JSONObject().put("delayMs", 600)))
        assertFalse(GridPhrase.closesNow(true, JSONObject().put("leavesApp", true)))
        assertFalse(GridPhrase.closesNow(true, null))
    }
}
