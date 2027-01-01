package tw.hoonsor.voicehub

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.bridge.SessionBridgeClient.Raw
import tw.hoonsor.voicehub.bridge.SessionBridgeClient.SentNoReply
import tw.hoonsor.voicehub.studio.Ratio
import tw.hoonsor.voicehub.studio.StudioModel
import tw.hoonsor.voicehub.studio.StudioModel.Snapshot
import tw.hoonsor.voicehub.studio.StudioModel.State
import tw.hoonsor.voicehub.studio.StudioModel.Watch
import tw.hoonsor.voicehub.studio.Studios
import java.time.ZoneId

class StudioModelTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val now = 1798560600000L // 2026-12-29 晚上（台北）
    private val m = Studios.MOTION
    private fun p(id: String, more: String = "") = """{"id":"$id","name":"$id 名稱","duration":12,"at":1798560583033.5,"layers":0,"busy":false,"job":null,"video":null,"draft":false$more}"""
    private fun job(kind: String, status: String, note: String = "") = ""","job":{"id":"j1","kind":"$kind","status":"$status","note":"$note","at":1798560525338}"""
    private fun busy(id: String, kind: String = "draft", status: String = "running") = p(id).replace(""""busy":false,"job":null""", """"busy":true${job(kind, status)}""")
    private fun failed(id: String, note: String) = p(id).replace(""","job":null""", job("draft", "failed", note))
    private fun draft(id: String) = p(id).replace(""""draft":false""", """"draft":true""")
    private fun done(id: String) = p(id).replace(""""layers":0""", """"layers":9""").replace(""""video":null""", """"video":{"url":"/x.mp4","draft":false,"old":false}""")
    private fun get(vararg rows: String, old: Snapshot = Snapshot(), w: List<Watch> = emptyList(), at: Long = now) =
        StudioModel.onProjects(m, old, w, Raw(200, rows.joinToString(",", "[", "]")), at, zone)

    @Test fun `四種狀態各開對的頁面，製作中排最前面`() {
        val s = get(draft("a"), done("b"), failed("c", "Claude 沒有完成"), busy("d")).snapshot
        assertEquals(listOf("d", "a", "b", "c"), s.rows.map { it.id })
        assertEquals(listOf(State.BUSY, State.DRAFT, State.DONE, State.FAILED), s.rows.map { it.state })
        assertEquals(listOf("/", "/draft.html?p=a", "/edit.html?p=b", "/#mine"), s.rows.map { it.path })
        assertEquals(listOf("畫草稿中", "草稿", "做好了", "沒做成"), s.rows.map { it.tag })
        assertEquals("Claude 沒有完成", s.rows[3].text)
        assertEquals(4, s.total); assertEquals(1, s.busy)
    }

    @Test fun `奇怪的編號不收，免得組出別的網址`() = assertEquals(listOf("ok"), get(p("../x"), p("ok"), p("a?b")).snapshot.rows.map { it.id })

    @Test fun `送出的草稿做好才通知，只通知一次`() {
        val w = listOf(Watch("a", now - 60_000))
        val going = get(busy("a"), w = w)
        assertTrue(going.news.isEmpty()); assertEquals(w, going.watches)
        val ok = get(draft("a"), w = going.watches)
        assertEquals("「a 名稱」的草稿畫好了", ok.news.single().title); assertEquals("/draft.html?p=a", ok.news.single().path)
        assertTrue(ok.watches.isEmpty()); assertTrue(get(draft("a"), w = ok.watches).news.isEmpty())
    }

    @Test fun `沒做成也通知並帶原因`() = get(failed("a", "超過 90 分鐘"), w = listOf(Watch("a", now))).news.single().let {
        assertEquals("「a 名稱」沒有做成", it.title); assertEquals("超過 90 分鐘", it.text)
    }

    @Test fun `網頁上開始的製作也會盯，只是修改中的不盯`() {
        assertEquals(listOf("a"), get(busy("a", "generate")).watches.map { it.id })
        assertTrue(get(busy("a", "draft", "done")).watches.isEmpty())
        assertEquals("修改中", get(busy("a", "draft", "done")).snapshot.rows.single().tag)
    }

    @Test fun `斷線時保留上次的清單與要盯的，太久的不再盯`() {
        val old = get(draft("a")).snapshot
        val u = StudioModel.onProjects(m, old, listOf(Watch("a", now), Watch("b", now - StudioModel.WATCH_LIMIT_MS)), Raw(0, null, java.net.UnknownHostException()), now, zone)
        assertEquals(old.rows, u.snapshot.rows); assertEquals("連不到電腦 A", u.snapshot.failure)
        assertEquals(listOf("a"), u.watches.map { it.id }); assertTrue(u.news.isEmpty())
        val h = StudioModel.header(u.snapshot, now, zone, false)
        assertTrue(h.warn); assertTrue(h.status.startsWith("連不到電腦 A・"))
        assertTrue(StudioModel.emptyText(m, Snapshot(failure = StudioModel.OFFLINE))!!.contains("Tailscale"))
    }

    @Test fun `被刪掉的作品不通知也不再盯`() = get(w = listOf(Watch("a", now))).let { assertTrue(it.news.isEmpty()); assertTrue(it.watches.isEmpty()) }

    @Test fun `剛送出一分鐘看一次，之後四分鐘`() {
        assertNull(StudioModel.nextCheckMs(emptyList(), now))
        assertEquals(60_000L, StudioModel.nextCheckMs(listOf(Watch("a", now - 60_000)), now))
        assertEquals(240_000L, StudioModel.nextCheckMs(listOf(Watch("a", now - 600_000)), now))
    }

    @Test fun `送出的內容與各種回應`() {
        val b = JSONObject(StudioModel.draftBody(Studios.MOTION, "motion-journey", " 做「圖書館」\n影片 ", Ratio.PORTRAIT))
        assertEquals("做「圖書館」\n影片", b.getString("prompt")); assertTrue(b.getBoolean("vertical")); assertEquals("motion-journey", b.getString("style"))
        assertEquals("mabc", StudioModel.onSent(Studios.MOTION, Raw(200, """{"id":"j1","project":"mabc"}""")).id)
        assertEquals("沒有送出：沒有這個風格", StudioModel.onSent(Studios.MOTION, Raw(400, """{"error":"沒有這個風格"}""")).message)
        assertTrue(StudioModel.onSent(Studios.MOTION, Raw(0, null, java.net.ConnectException())).message.contains("沒有送出"))
        // 已送到但沒回覆：不能說「沒有送出」，否則會做兩份
        StudioModel.onSent(Studios.MOTION, Raw(0, null, SentNoReply(java.net.SocketTimeoutException()))).let { assertNull(it.id); assertFalse(it.message.contains("沒有送出")) }
        assertNull(StudioModel.onSent(Studios.MOTION, Raw(200, "<html>")).id)
    }

    @Test fun `風格沿用上次選的，不在了用第一個`() {
        val s = StudioModel.parseStyles(Raw(200, """[{"id":"a","name":"甲","tagline":"t"},{"id":"b","name":"乙"},{"name":"壞的"}]"""))!!
        assertEquals(listOf("a", "b"), s.map { it.id })
        assertEquals("b", StudioModel.pickStyle(s, "b")); assertEquals("a", StudioModel.pickStyle(s, "z")); assertNull(StudioModel.pickStyle(emptyList(), "b"))
        assertEquals(s, StudioModel.parseStyles(Raw(200, StudioModel.encodeStyles(s))))
        assertNull(StudioModel.parseStyles(Raw(502, "")))
    }

    @Test fun `分段說的話接起來`() {
        assertEquals("你好", StudioModel.append("", " 你好 ")); assertEquals("你好，再見", StudioModel.append("你好", "再見")); assertEquals("你好。再見", StudioModel.append("你好。", "再見"))
    }

    @Test fun `只開工坊自己的網址；Tailscale 沒開才提醒`() {
        assertEquals("https://a.ts.net:8792/draft.html?p=x", StudioModel.pageUrl("https://a.ts.net:8792/", "/draft.html?p=x"))
        for (bad in listOf(null, "//evil.com", "https://evil.com", "@evil.com")) assertEquals("https://a.ts.net:8792/", StudioModel.pageUrl("https://a.ts.net:8792", bad))
        assertTrue(StudioModel.needsTailscale("https://a.ts.net:8792", false)); assertFalse(StudioModel.needsTailscale("https://a.ts.net:8792", true)); assertFalse(StudioModel.needsTailscale("http://10.0.2.2:1", false))
    }

    @Test fun `存檔讀回來一樣，壞檔當成沒有`() {
        val s = get(draft("a"), done("b")).snapshot
        assertEquals(s, StudioModel.decode(StudioModel.encode(s))); assertEquals(Snapshot(), StudioModel.decode("壞的"))
        val w = listOf(Watch("a", 5)); assertEquals(w, StudioModel.decodeWatches(StudioModel.encodeWatches(w))); assertTrue(StudioModel.decodeWatches(null).isEmpty())
    }

    // ---- 簡報工坊（v0.57.0）：風格很多、只有橫式 ----

    private fun many(n: Int) = (1..n).map { StudioModel.Style("s$it", "風格$it", if (it == 12) "手繪感" else "", if (it % 2 == 0) "雙" else "單") }

    @Test fun `風格多時先列 8 個，選中的一定在裡面`() {
        assertEquals(10, StudioModel.quickStyles(many(10), null).size)
        assertEquals((1..8).map { "s$it" }, StudioModel.quickStyles(many(17), "s3").map { it.id })
        assertEquals(listOf("s12") + (1..7).map { "s$it" }, StudioModel.quickStyles(many(17), "s12").map { it.id })
    }

    @Test fun `全部風格可以找名稱、說明與分類`() {
        assertEquals(setOf("單", "雙"), StudioModel.searchStyles(many(17), " ").keys)
        assertEquals(listOf("s12"), StudioModel.searchStyles(many(17), "手繪").values.flatten().map { it.id })
        assertEquals(8, StudioModel.searchStyles(many(17), "雙").values.flatten().size)
        assertTrue(StudioModel.searchStyles(many(17), "沒有這種").isEmpty())
        assertEquals(many(12), StudioModel.parseStyles(Raw(200, StudioModel.encodeStyles(many(12)))))
    }

    @Test fun `比例照工坊有的給，只有方形工坊才送 ratio`() {
        assertEquals(Ratio.LANDSCAPE, StudioModel.pickRatio(Studios.DECK, "portrait"))
        assertEquals(Ratio.PORTRAIT, StudioModel.pickRatio(Studios.MOTION, "portrait"))
        assertFalse(JSONObject(StudioModel.draftBody(Studios.DECK, "none", "x", Ratio.LANDSCAPE)).let { it.has("ratio") || it.getBoolean("vertical") })
        val image = Studios.MOTION.copy(ratios = Ratio.entries)
        JSONObject(StudioModel.draftBody(image, "a", "x", Ratio.SQUARE)).let { assertEquals("square", it.getString("ratio")); assertFalse(it.getBoolean("vertical")) }
        assertTrue(StudioModel.onSent(Studios.DECK, Raw(200, """{"project":"p1"}""")).message.contains("大約一分鐘"))
    }

    @Test fun `產圖工坊：預設方形、送 ratio，正式圖當成做好了`() {
        assertEquals(Ratio.SQUARE, StudioModel.pickRatio(Studios.IMAGE, null))
        JSONObject(StudioModel.draftBody(Studios.IMAGE, "ink-wash", "x", Ratio.PORTRAIT)).let { assertEquals("portrait", it.getString("ratio")); assertTrue(it.getBoolean("vertical")) }
        // 16 號 2026-12-31 的真實回應（刪掉用不到的欄位）
        val body = """[{"id":"p1","name":"草稿","at":1798729540181,"busy":false,"layers":0,"draft":true,"video":null,"job":{"kind":"draft","status":"done","note":"","at":1798729540180}},
            {"id":"p2","name":"成品","at":1798729398997,"busy":false,"layers":1,"draft":true,"video":{"old":false,"url":"/files/p2/a.jpg"},"job":{"kind":"build","status":"done","note":"","at":1798729398997}}]"""
        val u = StudioModel.onProjects(Studios.IMAGE, Snapshot(), listOf(Watch("p1", 1798729400000)), Raw(200, body), 1798729600000, java.time.ZoneId.of("Asia/Taipei"))
        assertEquals(listOf("草稿", "做好了"), u.snapshot.rows.map { it.tag })
        assertEquals("「草稿」的草稿畫好了", u.news.single().title)
    }

    @Test fun `製作中顯示進度說明，草稿有缺時通知說清楚`() {
        fun one(busy: Boolean, status: String, note: String) = StudioModel.onProjects(Studios.IMAGE, Snapshot(), listOf(Watch("p1", 1798729400000)),
            Raw(200, """[{"id":"p1","name":"園遊會","at":1798729540181,"busy":$busy,"layers":0,"draft":true,"video":null,"job":{"kind":"draft","status":"$status","note":"$note","at":1798729540180}}]"""),
            1798729600000, java.time.ZoneId.of("Asia/Taipei"))
        val slow = one(true, "running", "正在畫第 2 格（共 4 格），已經等 3 分鐘。產圖閘道現在回應很慢，會繼續等，可以先離開")
        assertTrue(slow.snapshot.rows.single().text.contains("開始・正在畫第 2 格（共 4 格），已經等 3 分鐘")); assertTrue(slow.news.isEmpty())
        assertTrue(one(true, "queued", "").snapshot.rows.single().text.endsWith("開始，做好會通知你"))
        val lost = one(false, "done", "有 1 格沒畫出來，到草稿頁按「再畫一次」")
        assertEquals("「園遊會」的草稿畫好了，但有缺", lost.news.single().title)
        assertEquals("有 1 格沒畫出來，到草稿頁按「再畫一次」", lost.news.single().text)
        for (leftover in listOf("正在畫分鏡草稿", "完成", "")) one(false, "done", leftover).let {
            assertEquals("「園遊會」的草稿畫好了", it.news.single().title); assertTrue(it.snapshot.rows.single().text.endsWith("更新"))
        }
    }

    @Test fun `盯得比閘道卡住的最長情況久`() {
        val since = 1798729400000
        val u = StudioModel.onProjects(Studios.IMAGE, Snapshot(), listOf(Watch("p1", since)),
            Raw(200, """[{"id":"p1","name":"x","at":1,"busy":true,"layers":0,"draft":true,"video":null,"job":{"kind":"draft","status":"running","note":"","at":1}}]"""), since + 80 * 60_000L, java.time.ZoneId.of("Asia/Taipei"))
        assertEquals(listOf(Watch("p1", since)), u.watches) // 4 格 × 每格最多 20 分鐘
    }

    @Test fun `每個工坊的識別不重複`() = assertEquals(Studios.ALL.size, Studios.ALL.map { it.key }.toSet().size)
}
