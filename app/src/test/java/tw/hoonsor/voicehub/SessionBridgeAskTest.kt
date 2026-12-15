package tw.hoonsor.voicehub

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.ai.ChatMessage
import tw.hoonsor.voicehub.ai.Planner
import tw.hoonsor.voicehub.ai.PlannedCall
import tw.hoonsor.voicehub.ai.ProviderPolicy
import tw.hoonsor.voicehub.bridge.SessionBridgeAsk
import tw.hoonsor.voicehub.bridge.SessionBridgeClient
import tw.hoonsor.voicehub.bridge.SessionBridgeTrigger
import tw.hoonsor.voicehub.bridge.SessionContext
import tw.hoonsor.voicehub.bridge.SessionContextMemory

/** 手機 AI 看得到電腦 A 對話內容＋問電腦（v0.41.0，session-bridge v0.6.0） */
class SessionBridgeAskTest {
    private val ctxJson = """
        {"ok": true, "speak": "「喚醒動作測試調試」閒置中。",
         "context": {"id": "abc", "title": "喚醒動作測試調試", "aliases": ["鍵盤"], "project": "31-Tapstrap Custom",
                     "status": "idle", "text": "【倬】第 50 到 67 項要測什麼？\n\n【Claude】第 50 項是點兩下喚醒…", "at": 1797300000000}}
    """.trimIndent()

    private val ctx = SessionContext("abc", "喚醒動作測試調試", listOf("鍵盤"), "31-Tapstrap Custom", "idle", "【倬】…\n\n【Claude】第 50 項是點兩下喚醒", 1L)

    // ---- context 解析 ----

    @Test fun parsesContext() {
        val a = SessionBridgeClient.answerFor(200, ctxJson)
        val c = a.context!!
        assertEquals("abc", c.id)
        assertEquals("喚醒動作測試調試", c.title)
        assertEquals(listOf("鍵盤"), c.aliases)
        assertEquals("31-Tapstrap Custom", c.project)
        assertEquals("idle", c.status)
        assertTrue(c.text.startsWith("【倬】第 50 到 67 項"))
        assertEquals(1797300000000L, c.at)
        assertEquals("「喚醒動作測試調試」閒置中。", a.speech)
    }

    @Test fun contextViaMessageAnswer() {
        // switch 走 POST，用 messageAnswerFor；2xx 時一樣要帶 context
        assertNotNull(SessionBridgeClient.messageAnswerFor(200, ctxJson).context)
    }

    @Test fun noContext() {
        assertNull(SessionBridgeClient.answerFor(200, """{"ok": true, "speak": "好"}""").context)
        assertNull(SessionBridgeClient.answerFor(200, """{"ok": true, "speak": "好", "context": null}""").context)
        assertNull(SessionBridgeClient.answerFor(200, """{"ok": true, "speak": "好", "context": {"title": "x", "text": "  "}}""").context)
        assertNull(SessionBridgeClient.answerFor(500, ctxJson).context)
        assertNull(SessionContext.parse(null))
        // aliases 缺漏或含 null 也不出錯
        val c = SessionContext.parse(JSONObject("""{"title": "t", "text": "內容", "aliases": [null, "", "鍵盤"]}"""))!!
        assertEquals(listOf("鍵盤"), c.aliases)
        assertEquals("", c.project)
    }

    @Test fun longContextKeepsTail() {
        val long = "舊".repeat(9000) + "最新"
        val c = SessionContext.parse(JSONObject().put("title", "t").put("text", long))!!
        assertEquals(SessionContext.MAX_TEXT, c.text.length)
        assertTrue(c.text.endsWith("最新"))
    }

    @Test fun memoryExpiresAfter30Minutes() {
        var now = 1_000L
        val m = SessionContextMemory { now }
        assertNull(m.current)
        assertFalse(m.hasCurrent)
        m.replace(ctx)
        assertEquals(ctx, m.current)
        assertTrue(m.hasCurrent)
        now += SessionContextMemory.VALID_MS
        assertNotNull(m.current)
        now += 1
        assertNull(m.current)
        assertFalse(m.hasCurrent)
    }

    @Test fun memorySwitchWithoutContextDropsOldContent() {
        var now = 1_000L
        val m = SessionContextMemory { now }
        m.replace(ctx)
        m.replace(null)                  // 切到另一個沒附內容的對話
        assertNull(m.current)
        assertTrue(m.hasCurrent)         // 但「問它」仍指剛切換的對話
        m.clear()
        assertFalse(m.hasCurrent)
    }

    // ---- 給 AI 的訊息組裝 ----

    private val base = listOf(
        ChatMessage("system", "系統提示"),
        ChatMessage("user", "上一句"),
        ChatMessage("assistant", "{}"),
        ChatMessage("user", "它說要測的第 50 到 67 項是哪些功能？"),
    )

    @Test fun messagesIncludeContext() {
        val out = Planner.withSessionContext(base, ctx, allowed = true, selfPackage = "tw.hoonsor.voicehub")
        assertEquals(base.size, out.size)
        assertEquals("system", out[0].role)
        assertTrue(out[0].content.startsWith("系統提示"))
        assertTrue(out[0].content.contains("喚醒動作測試調試"))
        assertTrue(out[0].content.contains("暱稱：鍵盤"))
        assertTrue(out[0].content.contains("第 50 項是點兩下喚醒"))
        assertTrue(out[0].content.contains("\"action\": \"bridge_ask\""))
        assertTrue(out[0].content.contains("\"target\": \"tw.hoonsor.voicehub\""))
        // 其他訊息原封不動（context 不寫進 history）
        assertEquals(base.drop(1), out.drop(1))
    }

    @Test fun messagesWithoutContextWhenOffOrExpired() {
        assertEquals(base, Planner.withSessionContext(base, ctx, allowed = false, selfPackage = "p"))
        assertEquals(base, Planner.withSessionContext(base, null, allowed = true, selfPackage = "p"))
        // 過期：記憶回 null
        var now = 0L
        val m = SessionContextMemory { now }
        m.replace(ctx)
        now += SessionContextMemory.VALID_MS + 1
        val out = Planner.withSessionContext(base, m.current, allowed = true, selfPackage = "p")
        assertEquals(base, out)
        assertFalse(out.any { it.content.contains("bridge_ask") })
    }

    @Test fun messagesWithoutSystemGetOne() {
        val out = Planner.withSessionContext(listOf(ChatMessage("user", "問題")), ctx, true, "p")
        assertEquals("system", out[0].role)
        assertEquals("問題", out[1].content)
    }

    @Test fun contextNotAllowedForMainlandProviders() {
        assertTrue(ProviderPolicy.sessionContextAllowed(true, "https://api.minimax.io/v1", "https://api.groq.com/openai/v1"))
        assertTrue(ProviderPolicy.sessionContextAllowed(true, "https://api.minimax.io/v1", null))
        assertFalse(ProviderPolicy.sessionContextAllowed(false, "https://api.minimax.io/v1", null))
        assertFalse(ProviderPolicy.sessionContextAllowed(true, "https://api.minimaxi.com/v1", null))
        assertFalse(ProviderPolicy.sessionContextAllowed(true, "https://api.minimax.io/v1", "https://api.deepseek.com"))
    }

    @Test fun bridgeAskCallFromAi() {
        val plan = Planner.parsePlan("""{"say": "", "calls": [{"target": "tw.hoonsor.voicehub", "action": "bridge_ask", "params": {"question": "喚醒動作測試的第 50 到 67 項要測什麼"}}]}""")
        assertEquals("喚醒動作測試的第 50 到 67 項要測什麼", Planner.bridgeAskQuestion(plan.calls.single()))
        assertNull(Planner.bridgeAskQuestion(PlannedCall("p", "bridge_ask", JSONObject().put("question", " "))))
        assertNull(Planner.bridgeAskQuestion(PlannedCall("p", "dispatch_send", JSONObject().put("question", "第 50 項"))))
    }

    // ---- bridge_ask／問電腦的請求內容 ----

    @Test fun askRequestBody() {
        val j = JSONObject(SessionBridgeClient.askBody("", "第 50 到 67 項要測什麼"))
        assertEquals("", j.getString("q"))
        assertEquals("第 50 到 67 項要測什麼", j.getString("question"))
        val k = JSONObject(SessionBridgeClient.askBody("鍵盤", "引號\"與\\反斜線"))
        assertEquals("鍵盤", k.getString("q"))
        assertEquals("引號\"與\\反斜線", k.getString("question"))
    }

    @Test fun askClientPostsToAskEndpointWith150sTimeout() {
        var url = ""
        var body = ""
        var timeout = 0
        val client = SessionBridgeClient(
            { "https://pc.example:8781/" },
            post = { u, b, t -> url = u; body = b; timeout = t; SessionBridgeClient.HttpResult(200, """{"ok": true, "id": "abc", "title": "鍵盤", "speak": "第 50 項是點兩下喚醒。"}""") },
        )
        val a = kotlinx.coroutines.runBlocking { client.askQuestion("第 50 項是什麼") }
        assertEquals("https://pc.example:8781/sessions/ask", url)
        assertEquals("", JSONObject(body).getString("q"))
        assertEquals("第 50 項是什麼", JSONObject(body).getString("question"))
        assertEquals(150_000, timeout)
        assertEquals("第 50 項是點兩下喚醒。", a.speech)
        assertTrue(a.ok)
    }

    @Test fun askErrorsSpeakServerReason() {
        val busy = SessionBridgeClient.messageAnswerFor(409, """{"ok": false, "error": "busy_asking", "speak": "上一題還在查，等一下再問。"}""")
        assertEquals("上一題還在查，等一下再問。", busy.speech)
        assertFalse(busy.ok)
        val amb = SessionBridgeClient.messageAnswerFor(200, """{"ok": false, "error": "ambiguous", "speak": "你是說第一個還是第二個？"}""")
        assertTrue(amb.awaitingPick)
    }

    @Test fun askNoReplyIsTransportSpeech() {
        val client = SessionBridgeClient(
            { "https://pc.example:8781" },
            post = { _, _, _ -> throw SessionBridgeClient.SentNoReply(java.net.SocketTimeoutException()) },
        )
        val a = kotlinx.coroutines.runBlocking { client.askQuestion("第 50 項是什麼") }
        assertEquals(SessionBridgeClient.ASK_NO_REPLY_SPEECH, a.speech)
        assertTrue(SessionBridgeClient.isTransportSpeech(a.speech))
    }

    // ---- 固定句型「問它」「幫我查」「問一下〈名稱〉」 ----

    private val names = listOf("喚醒動作測試調試", "鍵盤")

    @Test fun askItWithCurrent() {
        assertEquals(SessionBridgeAsk.Ask("", "第 50 到 67 項要測什麼"), SessionBridgeAsk.parse("問它第 50 到 67 項要測什麼", true, names))
        assertEquals(SessionBridgeAsk.Ask("", "測試清單在哪個檔案"), SessionBridgeAsk.parse("幫我問它，測試清單在哪個檔案？".removeSuffix("？"), true, names))
        assertEquals("剛剛改了哪些檔案", SessionBridgeAsk.parse("問一下它剛剛改了哪些檔案", true, names)?.question)
        assertEquals("第 50 項是什麼", SessionBridgeAsk.parse("幫我查第 50 項是什麼", true, names)?.question)
        assertEquals("測試計畫寫在哪裡", SessionBridgeAsk.parse("幫我查一下測試計畫寫在哪裡", true, names)?.question)
    }

    @Test fun askNamed() {
        // 名稱是目前對話的暱稱或標題：不用停頓
        assertEquals(SessionBridgeAsk.Ask("", "第 50 項要測什麼"), SessionBridgeAsk.parse("問一下鍵盤第 50 項要測什麼", true, names))
        assertEquals(SessionBridgeAsk.Ask("", "還有幾項沒測"), SessionBridgeAsk.parse("問喚醒動作測試調試還有幾項沒測", true, names))
        assertEquals(SessionBridgeAsk.Ask("", "第 3 項是什麼"), SessionBridgeAsk.parse("問一下鍵盤那個對話，第 3 項是什麼", true, names))
        // 明講「對話／視窗／專案」的其他名稱：q 帶名稱
        assertEquals(SessionBridgeAsk.Ask("語音總控", "測試跑完了沒"), SessionBridgeAsk.parse("問一下語音總控的對話，測試跑完了沒", false))
        assertEquals(SessionBridgeAsk.Ask("海報工坊", "用的是哪個模型"), SessionBridgeAsk.parse("問海報工坊專案用的是哪個模型", false))
    }

    @Test fun notAskWithoutCurrent() {
        // 沒有目前對話時「問它」「幫我查」都不成立
        assertNull(SessionBridgeAsk.parse("問它第 50 項是什麼", false))
        assertNull(SessionBridgeAsk.parse("幫我查第 50 項是什麼", false))
        // 暱稱不是目前對話的：沒明講對話不算
        assertNull(SessionBridgeAsk.parse("問一下鍵盤第 50 項要測什麼", false))
    }

    @Test fun notAskEvenWithCurrent() {
        listOf(
            "問一下明天天氣",             // 沒有對話名稱
            "問一下明天，天氣如何",
            "問一下老婆，晚餐吃什麼",     // 只靠停頓切開的名稱不算
            "幫我查明天天氣",             // 手機上的查詢
            "幫我查一下明天的行程",
            "幫我查公車幾點到",
            "幫我查美元匯率",
            "問它",                       // 沒有問題
            "問它好",
            "跟它說跑一下測試",           // 接續對話，不是問
            "利姆路派工幫我查一下測試",   // 派工觸發詞
            "問他明天要不要來",           // 他／她當成人
            "",
        ).forEach { assertNull(it, SessionBridgeAsk.parse(it, true, names)) }
    }

    @Test fun existingPhrasesNotStolen() {
        // 這些仍由既有句型處理（Orchestrator 先判斷 command／message／parse，問電腦排在後面）
        assertNotNull(SessionBridgeTrigger.parse("問一下語音總控專案的進度"))
        assertNotNull(SessionBridgeTrigger.parse("幫我查一下利姆路專案"))
        assertNotNull(SessionBridgeTrigger.message("跟它說跑一下測試"))
    }
}
