package tw.hoonsor.voicehub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.share.ReproduceRequest

/** 分享 › 做出一樣的成品（重現）的學習單 text（規格：raphael-dispatch docs/reproduce-api.md） */
class ReproduceRequestTest {
    private val yt = "https://www.youtube.com/watch?v=XXXX"

    @Test fun youtubeDetection() {
        assertTrue(ReproduceRequest.canSubscribe(yt))
        assertTrue(ReproduceRequest.canSubscribe("https://youtu.be/abc?si=1"))
        assertTrue(ReproduceRequest.canSubscribe("https://m.youtube.com/watch?v=x"))
        assertTrue(ReproduceRequest.canSubscribe("http://youtube.com/@channel"))
        assertFalse(ReproduceRequest.canSubscribe("https://example.com/youtube.com/"))
        assertFalse(ReproduceRequest.canSubscribe("https://notyoutube.com/watch"))
        assertFalse(ReproduceRequest.canSubscribe("https://vimeo.com/123"))
    }

    @Test fun subscribeFlagOnlyForYouTube() {
        assertTrue(ReproduceRequest.subscribeFlag(yt, true))
        assertFalse(ReproduceRequest.subscribeFlag(yt, false))
        assertFalse(ReproduceRequest.subscribeFlag("https://example.com/a", true)) // 非 YouTube 一律否
    }

    @Test fun noteBecomesOneLine() {
        assertEquals("只學 角色動作 和運鏡", ReproduceRequest.oneLine("  只學\n角色動作\r\n\n和運鏡  "))
        assertEquals("", ReproduceRequest.oneLine(" \n\t "))
    }

    @Test fun fullTextMatchesSpecExample() {
        assertEquals(
            "【重現】https://www.youtube.com/watch?v=XXXX\n訂閱頻道：是\n補充：只學角色動作\n來源：手機分享",
            ReproduceRequest.text(yt, subscribe = true, note = "只學角色動作"),
        )
    }

    @Test fun emptyNoteOmitsLine() {
        assertEquals(
            "【重現】https://example.com/post\n訂閱頻道：否\n來源：手機分享",
            ReproduceRequest.text("https://example.com/post", subscribe = true, note = "\n "),
        )
    }

    @Test fun multilineNoteIsFlattened() {
        val t = ReproduceRequest.text(yt, subscribe = false, note = "只分析\n不要動手")
        assertEquals(4, t.lines().size)
        assertTrue(t.contains("\n訂閱頻道：否\n補充：只分析 不要動手\n"))
        assertTrue(t.lines().first() == "【重現】$yt") // 網址後面不接其他字
    }

    @Test fun toasts() {
        assertEquals("已送出 #42，電腦 A 約 15 分鐘內開始做", ReproduceRequest.sentToast(42, "已送出第 42 號派工單。"))
        assertEquals("已送出派工單。", ReproduceRequest.sentToast(-1, "已送出派工單。"))
    }
}
