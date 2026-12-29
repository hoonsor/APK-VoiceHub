package tw.hoonsor.voicehub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.bridge.SessionBridgeClient.Raw
import tw.hoonsor.voicehub.share.RadarWidgetModel
import tw.hoonsor.voicehub.share.RadarWidgetModel.Kind
import tw.hoonsor.voicehub.share.RadarWidgetModel.Snapshot
import tw.hoonsor.voicehub.share.UploadPolicy
import java.time.Instant
import java.time.ZoneId

/** v0.54.0 桌面小工具「新知雷達」（F51）與分享轉 Podcast（F52）。資料全部虛構。 */
class RadarWidgetModelTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val now = Instant.parse("2026-12-29T13:00:00Z").toEpochMilli()

    private fun body(podcasts: String = "[]", podcastsOk: Boolean = true) = """{"ok":true,"podcasts_ok":$podcastsOk,"batch_date":"2026-12-29",
        "batch_count":56,"recommended":12,"podcasts":$podcasts,
        "items":[{"id":"gh-a","title":"note-garden","text":"整理筆記","source":"GitHub","score":5,"url":"https://knowledge-radar-nine.vercel.app/item/gh-a/"}]}"""

    private fun pod(state: String, note: String = "") = """[{"id":"yt-1","title":"虛構影片","state":"$state","note":"$note","url":"https://www.youtube.com/watch?v=abcDEF12_-3"}]"""
    private fun read(b: String, old: Snapshot = Snapshot()) = RadarWidgetModel.onResponse(old, Raw(200, b), now)

    @Test fun `Podcast 排在新知前面，狀態寫成標籤`() {
        val s = read(body(pod("processing")))
        assertEquals(listOf(Kind.PODCAST, Kind.ITEM), s.rows.map { it.kind })
        assertEquals(listOf("Podcast 製作中", "GitHub"), s.rows.map { it.tag })
        assertEquals(Kind.PODCAST_DONE, read(body(pod("done"))).rows[0].kind)
        assertEquals("Podcast 排隊中", read(body(pod("queued"))).rows[0].tag)
    }

    @Test fun `失敗或卡住時把原因寫出來並用警示色`() {
        val stuck = read(body(pod("queued", "NotebookLM 登入已過期"))).rows[0]
        assertEquals(Kind.PODCAST_FAILED to "NotebookLM 登入已過期", stuck.kind to stuck.text)
        assertEquals("再分享一次就會重做", read(body(pod("failed"))).rows[0].text)
    }

    @Test fun `電腦讀不到 Podcast 狀態時保留上次的`() {
        val old = read(body(pod("processing")))
        assertEquals(2, read(body(podcastsOk = false), old).rows.size)
        assertEquals(1, read(body(), old).rows.size)
    }

    @Test fun `連不上時照上次的顯示並說原因`() {
        val old = read(body())
        val off = RadarWidgetModel.onResponse(old, Raw(0, null, java.io.IOException()), now)
        assertEquals(old.rows, off.rows)
        val h = RadarWidgetModel.header(off, now, zone, 320)
        assertTrue(h.warn && h.status.startsWith("連不到電腦 A"))
        assertEquals("語音總機要更新", RadarWidgetModel.onResponse(Snapshot(), Raw(404, "{}"), now).failure)
        assertEquals("語音總機回應異常", RadarWidgetModel.onResponse(Snapshot(), Raw(200, "<html>"), now).failure)
        assertTrue(RadarWidgetModel.emptyText(Snapshot(failure = "連不到電腦 A"))!!.contains("Tailscale"))
        assertNull(RadarWidgetModel.emptyText(off))
    }

    @Test fun `標題列寫這批是哪天的`() {
        val h = RadarWidgetModel.header(read(body()), now, zone, 320)
        assertEquals("今天 56 則新知" to "推薦 12", h.count to h.sub)
        assertEquals("昨天", RadarWidgetModel.day("2026-12-28", now, zone))
        assertEquals("12/25", RadarWidgetModel.day("2026-12-25", now, zone))
        assertEquals("", RadarWidgetModel.header(read(body()), now, zone, 260).sub)
    }

    @Test fun `存檔讀回來一樣，壞掉的當成沒存過`() {
        val s = read(body(pod("done"))).copy(failure = "連不到電腦 A")
        assertEquals(s, RadarWidgetModel.decode(RadarWidgetModel.encode(s)))
        assertEquals(Snapshot(), RadarWidgetModel.decode("{壞掉"))
    }

    @Test fun `只開 https 網頁`() {
        assertEquals(RadarWidgetModel.SITE, RadarWidgetModel.safeUrl("intent://x"))
        assertEquals(RadarWidgetModel.SITE, RadarWidgetModel.safeUrl(null))
        assertEquals("https://a.test/", RadarWidgetModel.safeUrl("https://a.test/"))
    }

    @Test fun `暫存的分享分得出要送去哪個服務`() {
        assertEquals("podcast", UploadPolicy.service("podcast", ""))
        assertEquals("workshop", UploadPolicy.service("image", "poster"))
        assertEquals("workshop", UploadPolicy.service("", ""))   // v0.14 以前的暫存
        assertEquals("inbox", UploadPolicy.service("link", "poster"))
        assertEquals("inbox", UploadPolicy.service("image", "game-art"))
    }
}
