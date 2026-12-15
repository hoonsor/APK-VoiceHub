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
import tw.hoonsor.voicehub.agent.Orchestrator
import tw.hoonsor.voicehub.agent.Places
import tw.hoonsor.voicehub.bridge.SessionBridgeClient
import tw.hoonsor.voicehub.bridge.SessionBridgeTrigger
import tw.hoonsor.voicehub.bridge.SessionBridgeTrigger.Command
import tw.hoonsor.voicehub.bridge.SessionBridgeTrigger.Follow
import tw.hoonsor.voicehub.bridge.SessionBridgeTrigger.Kind
import tw.hoonsor.voicehub.calendar.CalendarTrigger
import tw.hoonsor.voicehub.command.CommandRules
import tw.hoonsor.voicehub.dispatch.DispatchTrigger
import java.time.LocalDate

/** v0.40.0 語音切換對話（電腦端 session-bridge v0.5.0）：切換、目前狀況、打開視窗、暱稱、它＝目前對話 */
class SessionBridgeSwitchTest {
    private fun c(s: String) = SessionBridgeTrigger.command(s)
    private fun assertSwitch(s: String, target: String, follow: Follow = Follow.NONE, text: String? = null) {
        assertEquals("「$s」", Command.Switch(target, follow, text), c(s))
    }

    // ---- 切換 ----
    @Test fun switchPhrases() {
        assertSwitch("切換至【鍵盤】視窗，告訴我目前狀況", "鍵盤", Follow.STATUS)
        assertSwitch("切換到鍵盤視窗", "鍵盤")
        assertSwitch("切到鍵盤", "鍵盤")
        assertSwitch("換到「語音總控」對話。", "語音總控")
        assertSwitch("切換到鍵盤的對話", "鍵盤")
        assertSwitch("切到鍵盤，它做到哪了？", "鍵盤", Follow.STATUS)
        assertSwitch("切到鍵盤目前狀況", "鍵盤", Follow.STATUS)
        assertSwitch("切換至鍵盤視窗告訴我最新回應", "鍵盤", Follow.STATUS)
        assertSwitch("切到鍵盤，它在做什麼", "鍵盤", Follow.STATUS)
        assertSwitch("切到鍵盤的進度", "鍵盤", Follow.STATUS)
        assertSwitch("請幫我切到海報工坊，現在的進度如何", "海報工坊", Follow.STATUS)
        // 後續是「跟它說〈內容〉」：內容保留原話標點
        assertSwitch("切到鍵盤，跟它說跑一下測試", "鍵盤", Follow.MESSAGE, "跑一下測試")
        assertSwitch("切到鍵盤跟它說跑一下測試。", "鍵盤", Follow.MESSAGE, "跑一下測試。")
        assertSwitch("切換到語音總控視窗，告訴它：commit 之後 push", "語音總控", Follow.MESSAGE, "commit 之後 push")
        assertSwitch("切到鍵盤，跟他說先別部署", "鍵盤", Follow.MESSAGE, "先別部署")
        // 有明講視窗時，名稱剛好是黑名單的字也可以（暱稱可能是任何字）
        assertSwitch("切到相機視窗", "相機")
    }

    @Test fun notSwitch() {
        val others = listOf(
            "切到下一首", "切換到靜音", "換到明天", "切到指令模式", "切換到指令模式", "切換到藍牙耳機",
            "切到下一頁", "切換到英文", "切換到飛航模式",
            // 後續不認得、沒有名稱、跟它說卻沒內容
            "切到鍵盤，看一下", "切到", "切換到視窗", "切到鍵盤，跟它說",
            // 派工觸發詞
            "利姆路切到鍵盤",
            "打開鍵盤", "",
        )
        for (s in others) assertNull("「$s」不該是切換，結果 ${c(s)}", c(s) as? Command.Switch)
    }

    // ---- 打開視窗 ----
    @Test fun openPhrases() {
        assertEquals(Command.Open("鍵盤"), c("打開鍵盤視窗"))
        assertEquals(Command.Open("鍵盤"), c("打開【鍵盤】視窗。"))
        assertEquals(Command.Open("語音總控"), c("幫我開啟語音總控的對話"))
        assertEquals(Command.Open("語音總控"), c("打開語音總控對話視窗"))
        assertEquals(Command.Open(""), c("打開它的視窗"))
        assertEquals(Command.Open(""), c("打開這個對話"))
        // 一定要有「視窗／對話」結尾，不搶一般「打開某 APP」
        for (s in listOf("打開鬧鐘", "打開 LINE", "打開手電筒", "打開設定視窗", "打開浮動視窗", "打開點擊功能", "打開對話", "開啟指令模式")) {
            assertNull("「$s」不該是打開對話視窗，結果 ${c(s)}", c(s))
        }
    }

    // ---- 暱稱 ----
    @Test fun aliasPhrases() {
        assertEquals(Command.Alias("喚醒動作測試調試", "鍵盤", false), c("把喚醒動作測試調試的暱稱設成鍵盤"))
        assertEquals(Command.Alias("喚醒動作測試調試", "鍵盤", false), c("把【喚醒動作測試調試】的暱稱設成「鍵盤」。"))
        assertEquals(Command.Alias("語音總控", "總控", false), c("幫語音總控加暱稱總控"))
        assertEquals(Command.Alias("語音總控", "總控", false), c("替語音總控取一個暱稱叫總控"))
        assertEquals(Command.Alias("海報工坊", "海報", false), c("海報工坊的暱稱叫海報"))
        assertEquals(Command.Alias("", "鍵盤", false), c("把它的暱稱設成鍵盤"))
        assertEquals(Command.Alias("", "鍵盤", false), c("幫這個對話加暱稱鍵盤"))
        assertEquals(Command.Alias("", "鍵盤", true), c("刪掉暱稱鍵盤"))
        assertEquals(Command.Alias("", "鍵盤", true), c("移除暱稱「鍵盤」"))
        assertEquals(Command.Alias("", "鍵盤", true), c("把暱稱鍵盤刪掉"))
        for (s in listOf("它的暱稱是什麼", "暱稱", "把它的暱稱設成什麼", "鍵盤的暱稱有哪些")) {
            assertNull("「$s」不該是暱稱指令，結果 ${c(s)}", c(s))
        }
    }

    // ---- 只問目前狀況（parse → STATUS，q 空白） ----
    @Test fun statusPhrases() {
        for (s in listOf("告訴我目前狀況", "目前狀況", "現在進度", "它做到哪了", "它現在做到哪", "目前的狀況如何？",
            "跟我說目前狀況", "這個對話的最新回應", "它在做什麼", "現在狀況", "目前進度")) {
            val q = SessionBridgeTrigger.parse(s)
            assertEquals("「$s」", Kind.STATUS, q?.kind)
            assertNull("「$s」不帶關鍵字", q?.keyword)
            assertEquals("/sessions/status?q=", q?.path)
        }
        // 有名稱的照舊是 latest；太空泛、人稱的照舊不算
        assertEquals(Kind.LATEST, SessionBridgeTrigger.parse("語音總控現在做到哪")?.kind)
        assertEquals(Kind.LATEST, SessionBridgeTrigger.parse("告訴我語音總控的最新進度")?.kind)
        for (s in listOf("進度如何", "狀況", "你說到哪了", "電池狀況", "交通狀況如何", "今天的最新進度", "他做到哪了", "下載進度", "派工單狀態")) {
            assertFalse("「$s」不該是目前狀況", SessionBridgeTrigger.parse(s)?.kind == Kind.STATUS)
        }
        assertEquals(45_000, SessionBridgeClient.timeoutFor(Kind.STATUS))
        assertEquals(8_000, SessionBridgeClient.timeoutFor(Kind.LATEST))
    }

    // ---- 它＝目前對話 ----
    @Test fun messageToCurrent() {
        assertEquals(SessionBridgeTrigger.Message("", "跑一下測試"), SessionBridgeTrigger.message("跟它說跑一下測試"))
        assertEquals(SessionBridgeTrigger.Message("", "跑一下測試"), SessionBridgeTrigger.message("告訴它，跑一下測試"))
        assertEquals(SessionBridgeTrigger.Message("", "先別部署"), SessionBridgeTrigger.message("跟這個對話說先別部署"))
        assertEquals(SessionBridgeTrigger.Message("", "先別部署"), SessionBridgeTrigger.message("告訴這個對話先別部署"))
        // 我／你／他／她仍拒絕；告訴我…不是傳訊息
        for (s in listOf("跟他說我晚點到", "跟她說生日快樂", "告訴我目前狀況", "跟我說目前狀況", "跟你說一件事", "跟它說", "告訴它")) {
            assertNull("「$s」不該是接續對話", SessionBridgeTrigger.message(s))
        }
        // q 空白照樣送出
        assertEquals("", JSONObject(SessionBridgeClient.messageBody(SessionBridgeTrigger.Message("", "x"))).getString("q"))
        assertEquals("電腦 A 收到了，但還沒回覆。等一下說「目前狀況」看看有沒有送出。", SessionBridgeClient.noReplySpeech(""))
    }

    /** 新句型不會被既有本機規則搶走（Orchestrator 裡語音總機排在這些之前，但反過來也要確認不重疊） */
    @Test fun existingRulesDoNotCatchNewPhrases() {
        val today = LocalDate.of(2026, 12, 15)
        for (s in listOf("切換至【鍵盤】視窗，告訴我目前狀況", "切到鍵盤，跟它說跑一下測試", "打開鍵盤視窗", "把它的暱稱設成鍵盤", "告訴我目前狀況", "跟它說跑一下測試")) {
            assertNull("方格句型搶走「$s」", GridPhrase.match(s))
            assertNull("行事曆搶走「$s」", CalendarTrigger.parse(s, today))
            assertNull("派工搶走「$s」", DispatchTrigger.parse(s))
            assertNull("查單搶走「$s」", DispatchTrigger.statusQuery(s))
            assertFalse("派工清單搶走「$s」", DispatchTrigger.listQuery(s))
            assertNull("指令模式開關搶走「$s」", CommandRules.modeSwitchCommand(s))
            assertNull("導航搶走「$s」", Places.goTo(s))
        }
        // 「打開鍵盤視窗」FastPath 本來會當成開 APP：靠 Orchestrator 把語音總機排在前面
        // 既有指令不會被新句型接走
        for (s in listOf("打開手電筒", "開啟指令模式", "切換到指令模式", "明天有什麼行程", "點擊 5 之 9", "打開 LINE", "回家")) {
            assertNull("「$s」被新句型接走", c(s))
        }
    }

    // ---- client ----
    @Test fun clientSwitchStatusOpenAlias() = runBlocking {
        val posts = mutableListOf<Triple<String, String, Int>>()
        val gets = mutableListOf<Pair<String, Int>>()
        val logs = mutableListOf<String>()
        var postReply = """{"ok":true,"id":"s1","title":"喚醒動作測試調試","speak":"已切換到鍵盤。它正在工作中。"}"""
        var getReply = """{"ok":true,"speak":"鍵盤閒置中，五分鐘前回應：測試都過了。"}"""
        val client = SessionBridgeClient(
            baseUrl = { "https://bridge.test/" },
            transport = { url, t -> gets += url to t; SessionBridgeClient.HttpResult(200, getReply) },
            onLog = { logs += it },
            post = { url, body, t -> posts += Triple(url, body, t); SessionBridgeClient.HttpResult(200, postReply) },
        )
        val sw = client.switchTo("鍵盤", followStatus = true)
        assertTrue(sw.ok)
        assertEquals("已切換到鍵盤。它正在工作中。", sw.speech)
        assertEquals("https://bridge.test/sessions/switch", posts[0].first)
        assertEquals("鍵盤", JSONObject(posts[0].second).getString("q"))
        assertEquals("status", JSONObject(posts[0].second).getString("follow"))
        assertEquals(45_000, posts[0].third)
        client.switchTo("鍵盤", followStatus = false)
        assertEquals("", JSONObject(posts[1].second).getString("follow"))

        val st = client.askForAnswer(SessionBridgeTrigger.parse("告訴我目前狀況")!!)
        assertEquals("鍵盤閒置中，五分鐘前回應：測試都過了。", st.speech)
        assertEquals("https://bridge.test/sessions/status?q=" to 45_000, gets[0])

        getReply = """{"ok":true,"url":"https://claude.ai/code/session_x","speak":"打開鍵盤。"}"""
        val op = client.openSession("鍵盤")
        assertEquals("https://claude.ai/code/session_x", op.url)
        assertEquals("https://bridge.test/sessions/open?q=%E9%8D%B5%E7%9B%A4" to 8_000, gets[1])
        client.openSession("")
        assertEquals("https://bridge.test/sessions/open?q=", gets[2].first)

        postReply = """{"ok":true,"speak":"已把鍵盤設成喚醒動作測試調試的暱稱。"}"""
        client.alias(Command.Alias("喚醒動作測試調試", "鍵盤", false))
        val ab = JSONObject(posts[2].second)
        assertEquals("https://bridge.test/voice-list/alias", posts[2].first)
        assertEquals("喚醒動作測試調試", ab.getString("q"))
        assertEquals("鍵盤", ab.getString("alias"))
        assertEquals("add", ab.getString("action"))
        client.alias(Command.Alias("", "鍵盤", true))
        assertEquals("remove", JSONObject(posts[3].second).getString("action"))
        assertEquals("", JSONObject(posts[3].second).getString("q"))
        // 紀錄不含對象、暱稱或內容
        assertFalse(logs.any { it.contains("鍵盤") || it.contains("喚醒") })
    }

    @Test fun answerParsing() {
        // 沒開 Remote Control：ok=false、沒有 url，只唸 speak
        val noUrl = SessionBridgeClient.answerFor(200, """{"ok":false,"error":"no_url","speak":"鍵盤沒有開 Remote Control。"}""")
        assertNull(noUrl.url)
        assertFalse(noUrl.ok)
        // ok=false 卻給了 url：不打開
        assertNull(SessionBridgeClient.answerFor(200, """{"ok":false,"url":"https://claude.ai/code/x","speak":"x"}""").url)
        // 反問第幾個
        val amb = SessionBridgeClient.answerFor(200, """{"ok":false,"error":"ambiguous","speak":"你是說第一個還是第二個？"}""")
        assertTrue(amb.awaitingPick)
        // 非 2xx 有 speak（status／open／switch／alias）：唸 speak
        assertEquals("找不到鍵盤。", SessionBridgeClient.messageAnswerFor(404, """{"ok":false,"error":"not_found","speak":"找不到鍵盤。"}""").speech)
        assertEquals(SessionBridgeClient.OFFLINE_SPEECH, SessionBridgeClient.speechForError(java.net.ConnectException()))
    }

    // ---- 專案規劃不再自動打開 Claude App ----
    @Test fun planProjectDoesNotOpenApp() {
        val r = SessionBridgeClient.openResultFor(200, """{"ok":true,"url":"https://claude.ai/code/session_x","speak":"已開好 109 號，之後說「109 目前狀況」問進度。"}""")
        assertEquals(SessionBridgeClient.OpenRoute.OPEN_URL, SessionBridgeClient.routeFor(r))
        val reply = Orchestrator.planSpeakReply(r)
        assertFalse("專案規劃不再跳到 Claude App", reply.leavesApp)
        assertEquals("已開好 109 號，之後說「109 目前狀況」問進度。", reply.text)
        assertTrue(reply.private)
        assertTrue(reply.localOnly)
    }

    @Test fun commandParsesNothingForEmpty() {
        assertNull(c("   "))
        assertNotNull(c("切到鍵盤"))
    }
}
