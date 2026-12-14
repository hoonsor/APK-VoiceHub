package tw.hoonsor.voicehub

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.agent.FastPath
import tw.hoonsor.voicehub.agent.GridPhrase
import tw.hoonsor.voicehub.agent.Places
import tw.hoonsor.voicehub.bridge.SessionBridgeClient
import tw.hoonsor.voicehub.bridge.SessionBridgeConfirm
import tw.hoonsor.voicehub.bridge.SessionBridgeTrigger
import tw.hoonsor.voicehub.bridge.SessionBridgeTrigger.Kind
import tw.hoonsor.voicehub.calendar.CalendarTrigger
import tw.hoonsor.voicehub.command.CommandRules
import tw.hoonsor.voicehub.dispatch.DispatchTrigger
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.LocalDate

/** v0.39.0 接續對話（M3）：「跟〈對象〉說〈內容〉」→ POST /sessions/message，等確認再 POST /sessions/message/confirm */
class SessionBridgeMessageTest {
    private fun m(s: String) = SessionBridgeTrigger.message(s)
    private fun assertMessage(s: String, target: String, text: String) {
        val r = m(s)
        assertNotNull("「$s」應該是接續對話", r)
        assertEquals("「$s」的對象", target, r!!.target)
        assertEquals("「$s」的內容", text, r.text)
    }

    // ---- 句型 ----
    @Test fun sayPhrases() {
        assertMessage("跟語音總控那個對話說：把測試跑一遍", "語音總控", "把測試跑一遍")
        assertMessage("跟語音總控說把測試跑一遍", "語音總控", "把測試跑一遍")
        assertMessage("跟語音總控說，把測試跑一遍。", "語音總控", "把測試跑一遍。")
        assertMessage("跟語音總控的對話說 把測試跑一遍", "語音總控", "把測試跑一遍")
        assertMessage("跟海報工坊專案講：先別部署", "海報工坊", "先別部署")
        assertMessage("跟海報工坊那個講先別部署", "海報工坊", "先別部署")
        assertMessage("和利姆路專案說收工", "利姆路", "收工")
        assertMessage("請幫我跟語音總控說：commit 之後 push", "語音總控", "commit 之後 push")
        // 內容保留原話的標點與大小寫（只有對象會清成關鍵字）
        assertMessage("跟 APK VoiceHub 說：改成 \"v2\"，再跑 lint", "apkvoicehub", "改成 \"v2\"，再跑 lint")
        // 明講專案時名稱有「鬧鐘」也可以
        assertMessage("跟鬧鐘專案說把貪睡改成十分鐘", "鬧鐘", "把貪睡改成十分鐘")
    }

    @Test fun tellPhrases() {
        assertMessage("告訴語音總控那個對話，把測試跑一遍", "語音總控", "把測試跑一遍")
        assertMessage("告訴語音總控：把測試跑一遍", "語音總控", "把測試跑一遍")
        assertMessage("告訴語音總控 把測試跑一遍", "語音總控", "把測試跑一遍")
        assertMessage("告訴語音總控對話把測試跑一遍", "語音總控", "把測試跑一遍")
        assertMessage("告訴海報工坊專案先別部署", "海報工坊", "先別部署")
        assertMessage("告訴語音總控說把測試跑一遍", "語音總控", "把測試跑一遍")
        // 中間沒有停頓也沒講「對話／專案」：切不開，不算（避免把內容當對象）
        assertNull(m("告訴語音總控把測試跑一遍"))
    }

    @Test fun notMessages() {
        val others = listOf(
            // 對象是人稱
            "跟我說語音總控的進度",
            "跟你說一件事",
            "跟他說我晚點到",
            "跟大家說明天放假",
            "告訴我語音總控的最新進度",
            "告訴我，明天有什麼行程",
            "告訴你一個秘密",
            // 派工觸發詞讓給派工
            "跟利姆路說語音總控的進度太慢",
            "告訴利姆路，幫鬧鐘加貪睡",
            "叫利姆路把 27 號專案跑一下收工",
            // 對象或內容空白
            "跟語音總控說",
            "跟語音總控說：",
            "跟說把測試跑一遍",
            "告訴語音總控",
            "告訴語音總控，",
            // 「請〈對象〉〈內容〉」不做
            "請語音總控把測試跑一遍",
            // 不像專案的對象（沒明講專案或對話）
            "跟明天說再見",
            // 其他既有指令
            "明天有什麼行程",
            "派工，幫鬧鐘 APP 加一個貪睡次數上限",
            "語音總控現在做到哪",
            "打開手電筒",
            "",
        )
        for (s in others) assertNull("「$s」不該是接續對話，結果 ${m(s)}", m(s))
    }

    /** 新句型不會被既有本機規則搶走，也不會被語音總機的查詢句型接走 */
    @Test fun existingRulesDoNotCatchMessages() {
        val today = LocalDate.of(2026, 12, 14)
        for (s in listOf("跟語音總控那個對話說：把測試跑一遍", "告訴海報工坊專案先別部署", "跟語音總控講先別部署")) {
            assertNull("FastPath 搶走「$s」", FastPath.match(s))
            assertNull("方格句型搶走「$s」", GridPhrase.match(s))
            assertNull("行事曆搶走「$s」", CalendarTrigger.parse(s, today))
            assertNull("派工搶走「$s」", DispatchTrigger.parse(s))
            assertNull("查單搶走「$s」", DispatchTrigger.statusQuery(s))
            assertFalse("派工清單搶走「$s」", DispatchTrigger.listQuery(s))
            assertNull("指令模式開關搶走「$s」", CommandRules.modeSwitchCommand(s))
            assertNull("導航搶走「$s」", Places.goTo(s))
        }
        // 「跟我說…的進度」照舊是查詢
        assertEquals(Kind.LATEST, SessionBridgeTrigger.parse("跟我說語音總控的進度")?.kind)
    }

    // ---- body 組法 ----
    @Test fun messageBody() {
        val body = SessionBridgeClient.messageBody(SessionBridgeTrigger.Message("語音總控", "改成 \"v2\"\n第二行"))
        val json = JSONObject(body)
        assertEquals(2, json.length())
        assertEquals("語音總控", json.getString("q"))
        assertEquals("改成 \"v2\"\n第二行", json.getString("text"))
    }

    // ---- 回應解析 ----
    @Test fun awaitingConfirmResponse() {
        val a = SessionBridgeClient.answerFor(200, """{"ok":true,"awaiting_confirm":true,"speak":"要跟語音總控說「把測試跑一遍」，確定嗎？"}""")
        assertTrue(a.awaitingConfirm)
        assertFalse(a.awaitingPick)
        assertEquals("要跟語音總控說「把測試跑一遍」，確定嗎？", a.speech)
        // 沒帶、false、沒 speak、非 2xx、看不懂：都不等確認
        assertFalse(SessionBridgeClient.answerFor(200, """{"ok":true,"speak":"送出了。"}""").awaitingConfirm)
        assertFalse(SessionBridgeClient.answerFor(200, """{"ok":true,"awaiting_confirm":false,"speak":"送出了。"}""").awaitingConfirm)
        assertFalse(SessionBridgeClient.answerFor(200, """{"ok":true,"awaiting_confirm":true}""").awaitingConfirm)
        assertFalse(SessionBridgeClient.answerFor(500, """{"awaiting_confirm":true,"speak":"x"}""").awaitingConfirm)
        assertFalse(SessionBridgeClient.answerFor(200, "<html>").awaitingConfirm)
        // ambiguous 優先：先選第幾個，選完 pick 的回應才會帶 awaiting_confirm
        val amb = SessionBridgeClient.answerFor(200, """{"ok":false,"error":"ambiguous","awaiting_confirm":true,"speak":"你是說第一個還是第二個？"}""")
        assertTrue(amb.awaitingPick)
        assertFalse(amb.awaitingConfirm)
    }

    @Test fun messageResponseNon2xxSpeaks() {
        // 非 2xx 但有 speak：唸 speak（電腦端說明為什麼不能送）
        assertEquals("這個對話不在釘選或語音清單裡，不能接續。",
            SessionBridgeClient.messageAnswerFor(409, """{"ok":false,"error":"not_allowed","speak":"這個對話不在釘選或語音清單裡，不能接續。"}""").speech)
        assertEquals("語音總機回應異常（HTTP 500）。", SessionBridgeClient.messageAnswerFor(500, "").speech)
        assertEquals("語音總機回應異常（HTTP 500）。", SessionBridgeClient.messageAnswerFor(500, """{"speak":null}""").speech)
        assertEquals(SessionBridgeClient.FORBIDDEN_SPEECH, SessionBridgeClient.messageAnswerFor(403, "forbidden").speech)
        assertFalse(SessionBridgeClient.messageAnswerFor(409, """{"awaiting_confirm":true,"speak":"x"}""").awaitingConfirm)
        // 2xx 跟 answerFor 一樣
        assertTrue(SessionBridgeClient.messageAnswerFor(200, """{"ok":false,"error":"ambiguous","speak":"第一個還是第二個？"}""").awaitingPick)
        assertTrue(SessionBridgeClient.messageAnswerFor(200, """{"ok":true,"awaiting_confirm":true,"speak":"確定嗎？"}""").awaitingConfirm)
    }

    @Test fun clientMessageFlow() = runBlocking {
        val seen = mutableListOf<Triple<String, String, Int>>()
        val logs = mutableListOf<String>()
        var reply = """{"ok":true,"awaiting_confirm":true,"speak":"要跟語音總控說「把測試跑一遍」，確定嗎？"}"""
        val client = SessionBridgeClient(
            baseUrl = { " https://bridge.test:8781/ " },
            transport = { _, _ -> error("不該用 GET") },
            onLog = { logs += it },
            post = { url, body, timeout -> seen += Triple(url, body, timeout); SessionBridgeClient.HttpResult(200, reply) },
        )
        val a = client.sendMessage(m("跟語音總控說：把測試跑一遍")!!)
        assertTrue(a.awaitingConfirm)
        assertEquals("https://bridge.test:8781/sessions/message", seen[0].first)
        assertEquals("語音總控", JSONObject(seen[0].second).getString("q"))
        assertEquals("把測試跑一遍", JSONObject(seen[0].second).getString("text"))
        assertEquals(60_000, seen[0].third)

        reply = """{"ok":true,"speak":"已送給語音總控。"}"""
        val c = client.confirmMessage("語音總控")
        assertEquals("已送給語音總控。", c.speech)
        assertFalse(c.awaitingConfirm)
        assertEquals("https://bridge.test:8781/sessions/message/confirm", seen[1].first)
        assertEquals("{}", seen[1].second)
        assertEquals(60_000, seen[1].third)
        // 紀錄只有種類、狀態、耗時，沒有對象或內容
        assertTrue(logs[0].startsWith("MESSAGE HTTP 200 "))
        assertTrue(logs[1].startsWith("CONFIRM HTTP 200 "))
        assertFalse(logs.any { it.contains("語音總控") || it.contains("測試") })
    }

    @Test fun clientConfirmNoReplyAndOffline() = runBlocking {
        val logs = mutableListOf<String>()
        // 已送出、等不到回應：不重送，請倬稍後查最新回應
        val slow = SessionBridgeClient({ "https://bridge.test" }, onLog = { logs += it },
            post = { _, _, _ -> throw SessionBridgeClient.SentNoReply(SocketTimeoutException("60s")) })
        assertEquals("電腦 A 收到了，但還沒回覆。等一下說「語音總控最新回應」看看有沒有送出。", slow.confirmMessage("語音總控").speech)
        assertEquals("電腦 A 收到了，但還沒回覆。等一下說「專案名稱最新回應」看看有沒有送出。", slow.confirmMessage(null).speech)
        assertFalse(slow.confirmMessage("語音總控").awaitingConfirm)
        assertTrue(logs.first().startsWith("CONFIRM 連線失敗 SentNoReply"))
        // 提示句講的「〈對象〉最新回應」真的會被語音總機當成查最新回應
        assertEquals(Kind.LATEST, SessionBridgeTrigger.parse("語音總控最新回應")?.kind)
        assertEquals("語音總控", SessionBridgeTrigger.parse("語音總控最新回應")?.keyword)
        // 連不到：沿用電腦 A 沒有回應
        for (e in listOf(SocketTimeoutException("8s"), java.net.ConnectException("refused"), UnknownHostException("desktop"))) {
            val off = SessionBridgeClient({ "https://bridge.test" }, post = { _, _, _ -> throw e })
            assertEquals(SessionBridgeClient.OFFLINE_SPEECH, off.sendMessage(SessionBridgeTrigger.Message("語音總控", "x")).speech)
            assertEquals(SessionBridgeClient.OFFLINE_SPEECH, off.confirmMessage("語音總控").speech)
        }
        // pick 的回應也可能帶 awaiting_confirm（GET /sessions/pick）
        val pick = SessionBridgeClient({ "https://bridge.test" }, { _, _ ->
            SessionBridgeClient.HttpResult(200, """{"ok":true,"awaiting_confirm":true,"speak":"要跟 A 說「x」，確定嗎？"}""")
        })
        assertTrue(pick.askForAnswer(SessionBridgeTrigger.Query(Kind.PICK, n = 1)).awaitingConfirm)
    }

    // ---- 等確認狀態 ----
    @Test fun confirmState() {
        var now = 5_000_000L
        val c = SessionBridgeConfirm { now }
        // 沒在等：一律 null
        assertNull(c.take("確定"))
        // 肯定
        c.arm("語音總控")
        assertTrue(c.active)
        assertEquals(SessionBridgeConfirm.Decision(true, "語音總控"), c.take("確定"))
        assertFalse(c.active)
        assertNull("用過就清掉", c.take("確定"))
        c.arm("語音總控")
        assertEquals(true, c.take("好")?.confirmed)
        c.arm(null)
        assertEquals(SessionBridgeConfirm.Decision(true, null), c.take("對，送出"))
        // 短句否定：不送
        c.arm("語音總控")
        assertEquals(SessionBridgeConfirm.Decision(false, "語音總控"), c.take("不要"))
        c.arm("語音總控")
        assertEquals(false, c.take("算了")?.confirmed)
        // 長的否定句是新指令：清掉確認、照常處理
        c.arm("語音總控")
        assertNull(c.take("不要，改成先跑 lint 再 commit"))
        assertFalse(c.active)
        // 講別的話：清掉確認
        c.arm("語音總控")
        assertNull(c.take("明天有什麼行程"))
        assertNull("說了別的話後已清掉", c.take("確定"))
        // 120 秒逾時
        c.arm("語音總控")
        now += SessionBridgeConfirm.WINDOW_MS - 1
        assertTrue(c.active)
        now += 1
        assertFalse(c.active)
        assertNull("過期後說確定也不送", c.take("確定"))
        assertEquals(120_000L, SessionBridgeConfirm.WINDOW_MS)
    }
}
