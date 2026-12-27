package tw.hoonsor.voicehub

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.bridge.SessionBridgeClient.Raw
import tw.hoonsor.voicehub.share.OutcomeWidgetModel
import tw.hoonsor.voicehub.share.OutcomeWidgetModel.Chip
import tw.hoonsor.voicehub.share.OutcomeWidgetModel.Row
import tw.hoonsor.voicehub.share.OutcomeWidgetModel.Snapshot
import tw.hoonsor.voicehub.share.OutcomeWidgetModel.Tone
import java.time.Instant
import java.time.ZoneId

/** v0.52.0 桌面小工具「分享成果」（F49）：成果資料 → 列與標籤、件數、標題列、存檔。資料全部虛構。 */
class OutcomeWidgetModelTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val now = Instant.parse("2026-12-27T04:04:00Z").toEpochMilli() // 週日 12:04

    private fun item(id: String, routes: String, outcomes: String = "{}", dispatch: String = "{}", failed: String = "{}", title: String = "短標題 $id") =
        """{"id":"$id","title":"很長的原始標題 $id","triage":{"short_title":"$title","routes":$routes},"outcomes":$outcomes,"dispatch":$dispatch,"failed":$failed}"""

    private fun body(vararg items: String) = """{"today":"2026-12-27","held":0,"items":[${items.joinToString(",")}]}"""
    private fun read(vararg items: String) = OutcomeWidgetModel.onResponse(Snapshot(), Raw(200, body(*items)), now)
    private fun chipsOf(item: String) = read(item).rows.single().chips

    @Test fun `有回報的狀態寫成標籤，等你排最前面`() {
        val c = chipsOf(item("a", """["video-style","reproduce","poster"]""",
            """{"video-style":{"state":"done","updated_at":"2026-12-26T10:00:00"},"reproduce":{"state":"waiting","updated_at":"2026-12-27T10:00:00"},"poster":{"state":"working","updated_at":"2026-12-27T10:00:00"}}"""))
        assertEquals(listOf(Chip("影片重現・等你", Tone.WAIT), Chip("海報・進行中", Tone.WORKING), Chip("影片風格・完成", Tone.DONE)), c)
    }

    @Test fun `還沒回報的依送出時間分排隊中與還沒回報`() {
        assertEquals("工具試做・排隊中", chipsOf(item("a", """["tool-lab"]""", dispatch = """{"tool-lab":{"at":"2026-12-26T23:00:00"}}""")).single().text)
        assertEquals("工具試做・還沒回報", chipsOf(item("a", """["tool-lab"]""", dispatch = """{"tool-lab":{"at":"2026-12-25T01:00:00"}}""")).single().text)
        assertEquals("改善流程・排隊中", chipsOf(item("a", """["workflow"]""")).single().text)
        assertEquals("改善流程・沒採用", chipsOf(item("a", """["workflow"]""", dispatch = """{"workflow":{"at":"2026-12-27T01:00:00","skipped":true}}""")).single().text)
        assertEquals("只給摘要", chipsOf(item("a", """["tell-me"]""")).single().text)
    }

    @Test fun `沒送出去的不能寫成排隊中`() {
        assertEquals(listOf(Chip("工具試做・沒送出", Tone.FAIL)), chipsOf(item("a", """["tool-lab"]""", failed = """{"tool-lab":{"label":"沒送出","text":"x"}}""")))
        assertEquals(listOf(Chip("讀不到內容", Tone.FAIL)), chipsOf(item("a", """["tell-me"]""", failed = """{"":{"label":"讀不到內容","text":"x"}}""")))
    }

    @Test fun `AI 還沒判斷、沒有短標題、沒看過的去處都不會壞`() {
        val s = read("""{"id":"x","title":"原始標題","triage":null,"outcomes":{},"dispatch":{},"failed":{}}""", item("y", """["new-shop"]"""), """{"title":"沒有編號"}""")
        assertEquals(listOf("原始標題", "短標題 y"), s.rows.map { it.title })
        assertEquals("AI 判斷中", s.rows[0].chips.single().text)
        assertEquals("new-shop・排隊中", s.rows[1].chips.single().text)
    }

    @Test fun `件數以項計，這週從週一算起`() {
        fun done(at: String) = """{"poster":{"state":"done","updated_at":"$at"}}"""
        val s = read(
            item("a", """["poster"]""", done("2026-12-21T00:01:00")), item("b", """["poster"]""", done("2026-12-20T23:59:00")),
            item("c", """["reproduce","tool-lab"]""", """{"reproduce":{"state":"waiting","updated_at":"2026-12-01T00:00:00"},"tool-lab":{"state":"waiting","updated_at":"2026-12-01T00:00:00"}}"""),
        )
        assertEquals(1, s.doneThisWeek)
        assertEquals(2, s.waiting)
        assertEquals(3, s.total)
    }

    @Test fun `超過上限時等你的留著、順序不變`() {
        val rows = (1..25).map { Row("$it", "t$it", listOf(if (it == 25) Chip("等", Tone.WAIT) else Chip("完", Tone.DONE))) }
        val kept = OutcomeWidgetModel.limit(rows).map { it.id }
        assertEquals((1..19).map { "$it" } + "25", kept)
    }

    @Test fun `連不上或看不懂時留著上次的清單，只記原因`() {
        val old = read(item("a", """["poster"]"""))
        fun fail(r: Raw) = OutcomeWidgetModel.onResponse(old, r, now + 1).also { assertEquals(old.rows, it.rows); assertEquals(old.fetchedAtMs, it.fetchedAtMs) }.failure
        assertEquals("連不到電腦 A", fail(Raw(0, null, java.net.SocketTimeoutException())))
        assertEquals("收件匣網址有誤", fail(Raw(0, null, java.net.MalformedURLException())))
        assertEquals("收件匣沒在執行", fail(Raw(502, "")))
        assertEquals("收件匣回應異常", fail(Raw(500, "")))
        assertEquals("收件匣回應異常", fail(Raw(200, "<html>")))
        assertEquals("收件匣回應異常", fail(Raw(200, "{}")))
        assertNull(OutcomeWidgetModel.onResponse(old.copy(failure = "x"), Raw(200, body()), now).failure)
    }

    @Test fun `標題列：正常、斷線、窄的、沒有等你的事、更新中`() {
        val s = Snapshot(listOf(Row("a", "t", emptyList())), waiting = 6, doneThisWeek = 4, total = 1, fetchedAtMs = now)
        with(OutcomeWidgetModel.header(s, now, zone, 360)) { assertEquals(listOf("等你 6", "這週完成 4 項", "12:04 更新"), listOf(count, sub, status)); assertFalse(warn) }
        with(OutcomeWidgetModel.header(s.copy(failure = "連不到電腦 A"), now, zone, 360)) { assertEquals("連不到電腦 A・12:04", status); assertEquals("", sub); assertTrue(warn) }
        with(OutcomeWidgetModel.header(s.copy(failure = "連不到電腦 A"), now, zone, 160)) { assertEquals("斷線 12:04", status) }
        assertEquals("", OutcomeWidgetModel.header(s, now, zone, 250).sub)
        assertEquals("沒有等你的事", OutcomeWidgetModel.header(s.copy(waiting = 0), now, zone, 360).count)
        assertEquals("更新中…", OutcomeWidgetModel.header(s, now, zone, 360, refreshing = true).status)
        assertEquals("分享成果", OutcomeWidgetModel.header(Snapshot(failure = "連不到電腦 A"), now, zone, 360).count)
    }

    @Test fun `標籤放不下收成加幾`() {
        assertEquals(3, OutcomeWidgetModel.chipsPerRow(360)); assertEquals(2, OutcomeWidgetModel.chipsPerRow(250)); assertEquals(3, OutcomeWidgetModel.chipsPerRow(0))
        assertTrue(OutcomeWidgetModel.isCompact(170)); assertFalse(OutcomeWidgetModel.isCompact(0)); assertFalse(OutcomeWidgetModel.isCompact(250))
        val c = listOf(Chip("a", Tone.WAIT), Chip("b", Tone.DONE), Chip("c", Tone.DONE))
        assertEquals(c.take(2) to 1, OutcomeWidgetModel.fit(c, 2)); assertEquals(c to 0, OutcomeWidgetModel.fit(c, 3))
    }

    @Test fun `存檔讀回一樣，壞掉的當成沒存過，不存網址與待決問題`() {
        val s = OutcomeWidgetModel.onResponse(Snapshot(), Raw(200, body(item("a", """["poster"]""", """{"poster":{"state":"waiting","ask":"機密問題","updated_at":"2026-12-27T00:00:00"}}"""))), now).copy(failure = "連不到電腦 A")
        val text = OutcomeWidgetModel.encode(s)
        assertEquals(s, OutcomeWidgetModel.decode(text))
        assertFalse(text.contains("機密問題"))
        listOf(null, "", "x", "{}", """{"rows":[{"id":"a"}]}""").forEach { assertEquals(Snapshot(), OutcomeWidgetModel.decode(it)) }
        assertEquals(JSONArray::class, JSONObject(text).getJSONArray("rows")::class)
    }

    @Test fun `網頁網址帶編號，空白說明分得出原因`() {
        assertEquals("https://pc.example/outcomes#20261227-ab", OutcomeWidgetModel.pageUrl("https://pc.example/ ", "20261227-ab"))
        assertEquals("https://pc.example/outcomes", OutcomeWidgetModel.pageUrl("https://pc.example", null))
        assertTrue(OutcomeWidgetModel.emptyText(Snapshot(failure = "連不到電腦 A"))!!.startsWith("連不到電腦 A"))
        assertTrue(OutcomeWidgetModel.emptyText(Snapshot(fetchedAtMs = 1))!!.startsWith("還沒有分享"))
        assertNull(OutcomeWidgetModel.emptyText(read(item("a", """["poster"]"""))))
    }
}
