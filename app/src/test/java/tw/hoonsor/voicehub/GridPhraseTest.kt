package tw.hoonsor.voicehub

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
}
