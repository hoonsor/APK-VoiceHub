package tw.hoonsor.voicehub

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.bridge.SessionBridgeClient
import tw.hoonsor.voicehub.bridge.SessionBridgeClient.Raw
import tw.hoonsor.voicehub.bridge.SessionJump
import tw.hoonsor.voicehub.bridge.SessionJump.Failure
import tw.hoonsor.voicehub.bridge.SessionJump.Item
import tw.hoonsor.voicehub.bridge.SessionJump.Match
import tw.hoonsor.voicehub.bridge.SessionJump.OpenResult

/** v0.50.0 對話跳轉（F47）：清單解析、篩選排序、開啟回應的判斷。資料全部虛構。 */
class SessionJumpTest {
    private fun item(
        id: String, title: String, vararg aliases: String,
        project: String = "", status: String = "idle", starred: Boolean = false, at: Long = 0,
    ) = Item(id, title, project, status, "desktop", at, starred, aliases.toList())

    /** 22 筆虛構對話 */
    private val items = listOf(
        item("local_01", "鍵盤巨集重寫", "鍵盤", project = "31-鍵盤巨集", starred = true, at = 900),
        item("local_02", "鍵盤配列研究", project = "31-鍵盤巨集", at = 950),
        item("local_03", "語音總控對話跳轉", "跳轉", "總控", project = "42-語音總控", at = 990),
        item("local_04", "備份腳本整理", "備份", project = "41-設定備份", status = "closed", at = 100),
        item("local_05", "每日備份演練", project = "41-設定備份", starred = true, at = 200),
        item("local_06", "海報工坊風格卡", "海報", project = "65-海報工坊", status = "busy", at = 980),
        item("local_07", "影片工廠旁白", "影片", project = "69-影片工廠", at = 300),
        item("local_08", "MOD 指令總表", "MOD", project = "87-claude MOD", starred = true, at = 400),
        item("local_09", "模組庫回收", "模組", project = "44-共用模組庫", at = 500),
        item("local_10", "簡報樣板庫", "簡報", project = "73-簡報樣板庫", status = "waiting", at = 600),
        item("local_11", "劇情標竿第二輪", project = "95-遊戲劇情", at = 610),
        item("local_12", "快速跳轉 M4", "跳轉工具", project = "117-對話快速跳轉", at = 620),
        item("local_13", "開機常駐服務", "常駐", project = "112-常駐服務", status = "closed", at = 630),
        item("local_14", "夜間精進檢討", project = "110-效率", at = 640),
        item("local_15", "函釋 RAG 切塊", "函釋", project = "54-函釋RAG", at = 650),
        item("local_16", "爬蟲大師節流", project = "96-爬蟲大師", at = 660),
        item("local_17", "3D 列印支架", "列印", project = "118-3D模型", at = 670),
        item("local_18", "嘴炮輸入法打包", "輸入法", project = "18-語音輸入", at = 680),
        item("local_19", "專案儀表板", "儀表板", project = "08-儀表板", at = 690),
        item("local_20", "手勢精靈腳本", project = "51-手勢精靈", at = 700),
        item("local_21", "ＡＢＣ 測試", "Ａb c", project = "99-測試", at = 710),
        item("cli:22", "命令列對話", "CLI", project = "40-利姆路", at = 720),
    )

    private fun ids(q: String) = SessionJump.filter(items, q).map { it.item.id }

    // ---- 篩選與排序 ----
    @Test fun emptyQueryListsAllStarredFirstThenRecent() {
        val r = SessionJump.filter(items, "  ")
        assertEquals(items.size, r.size)
        assertTrue(r.all { it.match == null })
        assertEquals(listOf("local_01", "local_08", "local_05"), r.take(3).map { it.item.id })   // 釘選：900、400、200
        assertEquals("local_03", r[3].item.id)                                                    // 沒釘選裡最近的
    }

    @Test fun aliasExactComesFirst() {
        // 「跳轉」：local_03 暱稱完全相符；local_12 暱稱開頭相符；雖然 local_12 沒比較舊也要排後面
        val r = SessionJump.filter(items, "跳轉")
        assertEquals(listOf("local_03", "local_12"), r.map { it.item.id })
        assertEquals(listOf(Match.ALIAS_EXACT, Match.ALIAS_PREFIX), r.map { it.match })
    }

    @Test fun aliasBeatsTitleAndProject() {
        // 「鍵盤」：01 暱稱完全相符；02 只有標題與專案符合
        assertEquals(listOf("local_01", "local_02"), ids("鍵盤"))
        // 「備份」：04 暱稱（沒釘選）排在 05 標題（釘選）前面
        assertEquals(listOf("local_04", "local_05"), ids("備份"))
    }

    @Test fun matchesTitleAndProject() {
        assertEquals(listOf("local_11"), ids("標竿"))
        assertEquals(Match.TITLE, SessionJump.filter(items, "標竿")[0].match)
        assertEquals(listOf("local_16"), ids("96"))
        assertEquals(Match.PROJECT, SessionJump.filter(items, "96")[0].match)
        assertTrue(ids("完全沒有這個字").isEmpty())
    }

    @Test fun normalizesWidthCaseAndSpaces() {
        assertEquals("abc", SessionJump.norm(" Ａb　C "))
        assertEquals(listOf("local_21"), ids("abc"))
        assertEquals(Match.ALIAS_EXACT, SessionJump.filter(items, "a B c")[0].match)
        assertEquals("local_08", ids("mod").first())
        assertEquals("cli:22", ids("ｃｌｉ").first())
    }

    @Test fun sameRankKeepsStarredThenRecent() {
        // 標題都含「鍵盤」但都沒有暱稱時：釘選在前
        val two = listOf(item("a", "鍵盤一", at = 999), item("b", "鍵盤二", starred = true, at = 1))
        assertEquals(listOf("b", "a"), SessionJump.filter(two, "鍵盤").map { it.item.id })
    }

    // ---- 顯示用文字 ----
    @Test fun labels() {
        assertEquals("工作中", SessionJump.statusLabel("busy"))
        assertEquals("等你核准", SessionJump.statusLabel("waiting"))
        assertEquals("電腦上沒在跑", SessionJump.statusLabel("closed"))
        assertEquals("paused", SessionJump.statusLabel("paused"))     // 沒看過的值照樣顯示
        assertEquals("", SessionJump.ago(1000, 0))
        assertEquals("剛剛", SessionJump.ago(1000, 990))
        assertEquals("剛剛", SessionJump.ago(1000, 2000))              // 手機時間比電腦慢也不出現負數
        assertEquals("5 分鐘前", SessionJump.ago(1000, 700))
        assertEquals("2 小時前", SessionJump.ago(10_000, 2_000))
        assertEquals("3 天前", SessionJump.ago(300_000, 30_000))
        assertEquals("22 個對話，其中 2 個電腦上沒在跑（手機開不了）", SessionJump.summary(items))
        assertEquals("1 個對話", SessionJump.summary(items.take(1)))
    }

    @Test fun openQueryPrefersAlias() {
        assertEquals("鍵盤", items[0].openQuery)
        assertEquals("鍵盤配列研究", items[1].openQuery)
        assertEquals("/sessions/open?q=%E9%8D%B5%E7%9B%A4", SessionJump.openPath(items[0]))
        assertEquals("/sessions/pick?n=2", SessionJump.pickPath(2))
        assertTrue(items[3].closed)
        assertFalse(items[0].closed)
    }

    // ---- 清單解析 ----
    private fun listBody() = JSONObject()
        .put("ok", true).put("count", 2).put("starred", 30).put("speak", "語音清單有 2 個。")
        .put(
            "items",
            JSONArray()
                .put(JSONObject().put("id", "local_a").put("title", "虛構對話甲").put("project", "01-測試").put("status", "idle")
                    .put("kind", "desktop").put("last_activity", 1766800000L).put("starred", true).put("in_voice_list", true)
                    .put("aliases", JSONArray().put("甲").put(" 乙 ")).put("future_field", 1))
                .put(JSONObject().put("id", "local_b").put("title", "虛構對話乙").put("aliases", JSONArray()))
                .put(JSONObject().put("id", "").put("title", "沒有 id 的不要"))
                .put("不是物件"),
        ).toString()

    @Test fun parsesList() {
        val r = SessionJump.parseList(Raw(200, listBody())) as SessionJump.ListResult.Ok
        assertEquals(30, r.starredOutside)
        assertEquals(2, r.items.size)
        assertEquals(Item("local_a", "虛構對話甲", "01-測試", "idle", "desktop", 1766800000L, true, listOf("甲", "乙")), r.items[0])
        assertEquals(Item("local_b", "虛構對話乙"), r.items[1])
    }

    private fun listFailure(raw: Raw) = (SessionJump.parseList(raw) as SessionJump.ListResult.Failed).notice.failure

    @Test fun listSourceDefaultsToClaude() {
        val body = JSONObject().put("ok", true).put("items", JSONArray()
            .put(JSONObject().put("id", "a").put("title", "甲"))
            .put(JSONObject().put("id", "b").put("title", "乙").put("source", "Antigravity")))
        val r = SessionJump.parseList(Raw(200, body.toString())) as SessionJump.ListResult.Ok
        assertEquals(listOf("claude", "antigravity"), r.items.map { it.source })
    }

    /** v0.51.1：語音總機 v0.8.0 的 remote 欄位；舊版沒有這個欄位＝不知道 */
    @Test fun listRemoteFieldIsOptional() {
        val body = JSONObject().put("ok", true).put("items", JSONArray()
            .put(JSONObject().put("id", "a").put("title", "甲").put("status", "idle").put("remote", true))
            .put(JSONObject().put("id", "b").put("title", "乙").put("status", "idle").put("remote", false))
            .put(JSONObject().put("id", "c").put("title", "丙").put("status", "idle"))
            .put(JSONObject().put("id", "d").put("title", "丁").put("status", "closed"))
            .put(JSONObject().put("id", "e").put("title", "戊").put("status", "idle").put("remote", "yes"))
            .put(JSONObject().put("id", "f").put("title", "己").put("status", "idle").put("remote", JSONObject.NULL)))
        val r = SessionJump.parseList(Raw(200, body.toString())) as SessionJump.ListResult.Ok
        assertEquals(listOf(true, false, null, null, null, null), r.items.map { it.remote })
        // 有欄位照欄位；沒有欄位只有「電腦上沒在跑」的算開不了
        assertEquals(listOf(false, true, false, true, false, false), r.items.map { it.unreachable })
    }

    @Test fun summaryUsesRemoteWhenListHasIt() {
        val old = listOf(item("a", "甲"), item("b", "乙", status = "closed"))
        assertEquals("2 個對話，其中 1 個電腦上沒在跑（手機開不了）", SessionJump.summary(old))
        val new = listOf(item("a", "甲").copy(remote = true), item("b", "乙").copy(remote = false), item("c", "丙", status = "closed").copy(remote = false))
        assertEquals("3 個對話，其中 2 個手機開不了（沒開 Remote Control 或沒在跑）", SessionJump.summary(new))
        assertEquals("1 個對話", SessionJump.summary(new.take(1)))
    }

    @Test fun listFailures() {
        assertEquals(Failure.OFFLINE, listFailure(Raw(0, null, java.net.ConnectException("refused"))))
        assertEquals(Failure.OFFLINE, listFailure(Raw(0, null, java.net.UnknownHostException("x"))))
        assertEquals(Failure.OFFLINE, listFailure(Raw(0, null, java.net.SocketTimeoutException("t"))))
        assertEquals(Failure.BAD_SETTING, listFailure(Raw(0, null, java.net.MalformedURLException("no protocol"))))
        assertEquals(Failure.FORBIDDEN, listFailure(Raw(403, """{"ok":false,"error":"forbidden","speak":"拒絕"}""")))
        assertEquals(Failure.HTTP, listFailure(Raw(502, "Bad Gateway")))
        assertEquals(Failure.BAD_RESPONSE, listFailure(Raw(200, "<html>")))
        assertEquals(Failure.BAD_RESPONSE, listFailure(Raw(200, """{"ok":true}""")))
        val n = (SessionJump.parseList(Raw(0, null, java.net.ConnectException())) as SessionJump.ListResult.Failed).notice
        assertTrue(n.title.contains("連不到電腦 A"))
        assertTrue(n.detail.contains("Tailscale"))
    }

    // ---- 開啟回應 ----
    private val url = "https://claude.ai/code/session_01FAKEfakeFAKEfake"
    private fun open(body: String, id: String = "local_a", code: Int = 200, allowPick: Boolean = true) =
        SessionJump.parseOpen(Raw(code, body), id, allowPick)
    private fun refusal(r: OpenResult) = (r as OpenResult.Refused).notice.failure

    @Test fun openOk() {
        assertEquals(OpenResult.Url(url), open("""{"ok":true,"id":"local_a","url":"$url","speak":"在 Claude App 打開。"}"""))
        // 舊版電腦端沒回 id 也接受
        assertEquals(OpenResult.Url(url), open("""{"ok":true,"url":"$url"}"""))
    }

    @Test fun openRefusesOtherSessionAndBadLinks() {
        assertEquals(Failure.WRONG_SESSION, refusal(open("""{"ok":true,"id":"local_zzz","url":"$url"}""")))
        for (bad in listOf("http://claude.ai/code/session_1", "https://evil.example/code/session_1", "https://claude.ai/code/", "https://claude.ai/login", "intent://x", "")) {
            assertEquals(bad, Failure.BAD_LINK, refusal(open(JSONObject().put("ok", true).put("id", "local_a").put("url", bad).toString())))
        }
        assertTrue(SessionJump.isSessionUrl(url))
        assertFalse(SessionJump.isSessionUrl("https://claude.ai.evil.example/code/session_1"))
    }

    @Test fun openNoRemote() {
        val r = open("""{"ok":false,"error":"no_remote","speak":"「虛構」沒有開 Remote Control（或程式沒在跑），手機打不開，要在電腦上看。"}""") as OpenResult.Refused
        assertEquals(Failure.NO_REMOTE, r.notice.failure)
        assertTrue(r.notice.title.contains("手機開不了"))
        assertTrue(r.notice.detail.contains("Remote Control"))
    }

    private fun ambiguous(vararg ids: String) = JSONObject().put("ok", false).put("error", "ambiguous").put("speak", "你是說第一個還是第二個？")
        .put("candidates", JSONArray().apply { ids.forEachIndexed { i, id -> put(JSONObject().put("n", i + 1).put("id", id).put("title", "虛構$i")) } }).toString()

    @Test fun openAmbiguousPicksOurs() {
        assertEquals(OpenResult.Pick(2), open(ambiguous("local_x", "local_a", "local_y")))
        assertEquals(Failure.AMBIGUOUS, refusal(open(ambiguous("local_x", "local_y"))))
        // 選完還是反問：不再選，直接說分不出來
        assertEquals(Failure.AMBIGUOUS, refusal(open(ambiguous("local_x", "local_a"), allowPick = false)))
    }

    @Test fun openOtherFailures() {
        assertEquals(Failure.NOT_FOUND, refusal(open("""{"ok":false,"error":"not_found","speak":"找不到"}""")))
        assertEquals(Failure.BAD_RESPONSE, refusal(open("""{"ok":false,"error":"something_new"}""")))
        assertEquals(Failure.BAD_RESPONSE, refusal(open("not json")))
        assertEquals(Failure.FORBIDDEN, refusal(open("{}", code = 403)))
        assertEquals(Failure.HTTP, refusal(open("", code = 500)))
        assertEquals(Failure.OFFLINE, refusal(SessionJump.parseOpen(Raw(0, null, java.io.IOException("x")), "local_a")))
    }

    // ---- 用戶端：原樣回應 ----
    @Test fun getRawPassesThroughAndLogsWithoutContent() = runBlocking {
        val logs = mutableListOf<String>()
        var asked = ""
        val c = SessionBridgeClient({ "https://pc.example:8781/" }, transport = { u, _ -> asked = u; SessionBridgeClient.HttpResult(200, listBody()) }, onLog = { logs += it })
        val raw = c.getRaw("/voice-list", "LIST")
        assertEquals("https://pc.example:8781/voice-list", asked)
        assertEquals(200, raw.code)
        assertNull(raw.error)
        assertEquals(1, logs.size)
        assertTrue(logs[0].startsWith("LIST HTTP 200 "))
        assertFalse(logs[0].contains("虛構"))

        val down = SessionBridgeClient({ "https://pc.example:8781" }, transport = { _, _ -> throw java.net.ConnectException("down") }, onLog = { logs += it })
        val r2 = down.getRaw("/voice-list", "LIST")
        assertEquals(0, r2.code)
        assertNull(r2.body)
        assertTrue(r2.error is java.net.ConnectException)
        assertTrue(logs[1].startsWith("LIST 連線失敗 ConnectException"))
    }
}
