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

    // ---- 來源標籤（v0.56.0） ----

    private val sources = listOf("github" to "GitHub", "skill" to "技能", "youtube" to "YouTube", "community" to "社群")
    private fun batch(vararg n: Pair<String, Int>, podcasts: String = "[]") = read("""{"ok":true,"podcasts_ok":true,"batch_date":"2026-12-29","batch_count":56,
        "recommended":12,"podcasts":$podcasts,"sources":[${sources.joinToString(",") { """{"key":"${it.first}","label":"${it.second}"}""" }}],
        "items":[${n.flatMap { (k, c) -> (1..c).map { """{"id":"$k-$it","title":"t","text":"","source":"${sources.toMap()[k]}","source_key":"$k","url":"https://a.test/"}""" } }.joinToString(",")}]}""")
    private fun bar(s: Snapshot, filter: String = "", page: Int? = null, avail: Int = 1000) = RadarWidgetModel.tabBar(s, filter, page, avail) { it.length * 10 }
    private fun texts(b: RadarWidgetModel.TabBar) = b.tabs.map { it.text }

    @Test fun `標籤照電腦給的分類與順序，沒有新知的不顯示`() {
        val s = batch("community" to 2, "youtube" to 1, "github" to 3)
        assertEquals(listOf("全部", "GitHub 3", "YouTube 1", "社群 2"), texts(bar(s)))
        assertEquals("全部", bar(s).tabs.single { it.on }.text)
        assertEquals("YouTube 1", bar(s, "youtube").tabs.single { it.on }.text)
        assertEquals(emptyList<String>(), texts(bar(Snapshot())))
    }

    @Test fun `選了就只剩那一類，Podcast 跟著 YouTube`() {
        val s = batch("github" to 3, "youtube" to 1, podcasts = pod("done"))
        assertEquals(5, RadarWidgetModel.visible(s, "").size)
        assertEquals(setOf("GitHub"), RadarWidgetModel.visible(s, "github").map { it.tag }.toSet())
        assertEquals(listOf("可以聽了", "YouTube"), RadarWidgetModel.visible(s, "youtube").map { it.tag })
    }

    @Test fun `選著的類別這批沒有時，標籤留著並說明`() {
        val s = batch("github" to 1)
        assertEquals(listOf("全部", "GitHub 1", "YouTube 0"), texts(bar(s, "youtube")))
        assertTrue(RadarWidgetModel.emptyText(s, "youtube")!!.contains("「YouTube」"))
        assertNull(RadarWidgetModel.emptyText(s, "github"))
    }

    @Test fun `放不下先拿掉則數，再不下就用更多輪流換`() {
        val s = batch("github" to 1, "skill" to 1, "youtube" to 1, "community" to 1)
        assertEquals(listOf("全部", "GitHub", "技能", "YouTube", "社群"), texts(bar(s, avail = 200)))   // 有則數要 270，沒有則數要 190
        val p0 = bar(s, avail = 130)
        assertEquals(listOf("全部", "GitHub", "技能") to 1, texts(p0) to p0.next)
        val p1 = bar(s, page = 1, avail = 130)
        assertEquals(listOf("全部", "YouTube", "社群") to 0, texts(p1) to p1.next)
        assertEquals("YouTube", bar(s, "youtube", avail = 130).tabs.single { it.on }.text)   // 選著的那一頁
        assertEquals(1, bar(s, avail = 10).next)                                               // 再窄也不會卡住
    }

    @Test fun `語音總機還是舊版時用收到的來源湊標籤`() = assertEquals(listOf("全部", "GitHub 1"), texts(bar(read(body()))))

    @Test fun `標籤存檔讀回來一樣，舊版存檔也讀得懂`() {
        val s = batch("github" to 2, podcasts = pod("done"))
        assertEquals(s, RadarWidgetModel.decode(RadarWidgetModel.encode(s)))
        val old = """{"date":"2026-12-29","count":5,"rec":1,"at":1,"rows":[{"id":"a","title":"t","text":"","tag":"GitHub","url":"https://a.test/","kind":"ITEM"}]}"""
        assertEquals(1, RadarWidgetModel.decode(old).rows.size)
        assertTrue(!RadarWidgetModel.tabsFit(110) && RadarWidgetModel.tabsFit(180) && RadarWidgetModel.tabsFit(0))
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
