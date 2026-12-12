package tw.hoonsor.voicehub

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.agent.FastPath
import tw.hoonsor.voicehub.agent.GridPhrase
import tw.hoonsor.voicehub.agent.Places
import tw.hoonsor.voicehub.bridge.SessionBridgeClient
import tw.hoonsor.voicehub.bridge.SessionBridgeTrigger
import tw.hoonsor.voicehub.bridge.SessionBridgeTrigger.Kind
import tw.hoonsor.voicehub.calendar.CalendarTrigger
import tw.hoonsor.voicehub.command.CommandRules
import tw.hoonsor.voicehub.dispatch.DispatchTrigger
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.LocalDate

/** 語音總機（session-bridge）：句型解析與回應轉成要唸的話 */
class SessionBridgeTest {
    private fun q(s: String) = SessionBridgeTrigger.parse(s)
    private fun assertQuery(s: String, kind: Kind, keyword: String? = null, archived: Boolean = false) {
        val r = q(s)
        assertEquals("「$s」的種類", kind, r?.kind)
        assertEquals("「$s」的關鍵字", keyword, r?.keyword)
        assertEquals("「$s」的包含封存", archived, r?.includeArchived)
    }

    // ---- 找一下〈X〉（專案／的對話）→ /sessions?q=X ----
    @Test fun search() {
        assertQuery("找一下語音總控專案", Kind.SEARCH, "語音總控")
        assertQuery("查一下語音總控的對話", Kind.SEARCH, "語音總控")
        assertQuery("找一下利姆路專案的對話", Kind.SEARCH, "利姆路")
        assertQuery("幫我找一下海報工坊的對話。", Kind.SEARCH, "海報工坊")
        assertQuery("查詢語音總控相關的對話", Kind.SEARCH, "語音總控")
        assertQuery("列出鬧鐘APP的對話", Kind.SEARCH, "鬧鐘app")
        assertQuery("語音總控有哪些對話", Kind.SEARCH, "語音總控")
        assertQuery("利姆路專案有幾個對話", Kind.SEARCH, "利姆路")
        assertQuery("找一下 42 號專案", Kind.SEARCH, "42號")
    }

    // ---- 〈X〉現在做到哪／進度／狀況／最新回應 → /sessions/latest?q=X ----
    @Test fun latest() {
        assertQuery("語音總控現在做到哪", Kind.LATEST, "語音總控")
        assertQuery("語音總控專案做到哪了", Kind.LATEST, "語音總控")
        assertQuery("利姆路專案的進度", Kind.LATEST, "利姆路")
        assertQuery("海報工坊的狀況如何", Kind.LATEST, "海報工坊")
        assertQuery("語音總控的最新回應", Kind.LATEST, "語音總控")
        assertQuery("語音總控最新一則回應是什麼？", Kind.LATEST, "語音總控")
        assertQuery("看一下語音總控的進度", Kind.LATEST, "語音總控")
        assertQuery("查一下利姆路專案現在的進度", Kind.LATEST, "利姆路")
        // 明講「專案」時，名稱裡有「鬧鐘」也照查
        assertQuery("鬧鐘專案做到哪", Kind.LATEST, "鬧鐘")
        assertQuery("語音總控的對話現在做到哪裡", Kind.LATEST, "語音總控")
        assertQuery("語音總控專案現在怎麼樣了", Kind.LATEST, "語音總控")
        assertQuery("告訴我語音總控的最新進度", Kind.LATEST, "語音總控")
    }

    // ---- 有幾個對話／有哪些在工作 → /stats ----
    @Test fun stats() {
        assertQuery("現在總共有幾個對話", Kind.STATS)
        assertQuery("有幾個對話", Kind.STATS)
        assertQuery("目前有多少對話", Kind.STATS)
        assertQuery("有哪些在工作", Kind.STATS)
        assertQuery("有哪些對話在工作？", Kind.STATS)
        assertQuery("現在哪些對話正在跑", Kind.STATS)
        assertQuery("有幾個對話在工作", Kind.STATS)
        assertQuery("對話總共有幾個", Kind.STATS)
        assertQuery("電腦A有幾個對話", Kind.STATS)
        assertQuery("Claude 對話有幾個", Kind.STATS)
        assertQuery("我的對話有幾個", Kind.STATS)
        assertQuery("看一下對話統計", Kind.STATS)
    }

    // ---- 最近最常用的對話的最新回應 → /sessions/top ----
    @Test fun top() {
        assertQuery("我最近最常用的對話的最新回應是什麼", Kind.TOP)
        assertQuery("最近最常用的對話最新一則回應", Kind.TOP)
        assertQuery("最常用的對話", Kind.TOP)
        assertQuery("最常用的那個對話做到哪了", Kind.TOP)
        assertQuery("看一下這週最常用的對話說了什麼", Kind.TOP)
    }

    // ---- 包含封存 → include_archived=true ----
    @Test fun includeArchived() {
        assertQuery("現在總共有幾個對話，包含封存", Kind.STATS, archived = true)
        assertQuery("找一下語音總控的對話包含封存的", Kind.SEARCH, "語音總控", archived = true)
        assertQuery("連封存的也算，語音總控有幾個對話", Kind.SEARCH, "語音總控", archived = true)
        assertQuery("語音總控做到哪（含封存）", Kind.LATEST, "語音總控", archived = true)
    }

    @Test fun paths() {
        assertEquals("/sessions?q=%E8%AA%9E%E9%9F%B3%E7%B8%BD%E6%8E%A7", q("找一下語音總控的對話")!!.path)
        assertEquals("/sessions/latest?q=%E5%88%A9%E5%A7%86%E8%B7%AF&include_archived=true", q("利姆路專案做到哪，包含封存")!!.path)
        assertEquals("/stats", q("有幾個對話")!!.path)
        assertEquals("/stats?include_archived=true", q("包含封存有幾個對話")!!.path)
        // /sessions/top 契約沒有 include_archived
        assertEquals("/sessions/top", q("最常用的對話，包含封存")!!.path)
        assertEquals("/sessions?q=hello%20world", SessionBridgeTrigger.Query(Kind.SEARCH, "hello world").path)
    }

    // ---- 不該命中：既有指令要照舊走自己的路 ----
    @Test fun doesNotStealExistingCommands() {
        val others = listOf(
            // 派工、專案規劃、查單
            "派工，幫鬧鐘 APP 加一個貪睡次數上限",
            "派工語音總控的進度",
            "叫利姆路把 27 號專案跑一下收工",
            "跟利姆路說語音總控的進度太慢",
            "我有個點子，做一個記帳工具",
            "專案規劃，我想做一個出國旅遊規劃的 APP",
            "第 12 號派工單進度如何",
            "12 號單做好了沒",
            "三號單現在什麼狀態",
            "我的派工單有哪些",
            "派工單狀態",
            // 行事曆
            "明天有什麼行程",
            "查一下明天的行程",
            "今天行程的狀況",
            // FastPath／離線句型／常用指令
            "打開手電筒",
            "媒體音量調到三十",
            "電池狀況",
            "電量還剩多少",
            "下載進度",
            "交通狀況如何",
            "今天的最新進度",
            "查一下天氣",
            "找一下附近的加油站",
            "早上七點半叫我",
            "計時五分鐘",
            "打開 LINE",
            "回家",
            "去台北車站",
            "開啟指令模式",
            "點擊 5 之 9",
            // 太空泛、沒有專案名稱
            "目前進度",
            "進度如何",
            "現在狀況",
            "你說到哪了",
            "確定",
            "取消",
            "",
        )
        for (s in others) assertNull("「$s」不該被語音總機接走，結果 ${q(s)}", q(s))
    }

    /** 反過來：語音總機的句子也不會被既有的本機規則搶走（除了刻意排在前面的派工觸發詞「利姆路」） */
    @Test fun existingRulesDoNotCatchBridgePhrases() {
        val today = LocalDate.of(2026, 12, 12)
        val phrases = listOf(
            "找一下語音總控專案", "語音總控現在做到哪", "語音總控的進度", "現在總共有幾個對話",
            "有哪些在工作", "我最近最常用的對話的最新回應是什麼", "語音總控的最新回應", "查一下語音總控的對話",
        )
        for (s in phrases) {
            assertNull("FastPath 搶走「$s」", FastPath.match(s))
            assertNull("方格句型搶走「$s」", GridPhrase.match(s))
            assertNull("行事曆搶走「$s」", CalendarTrigger.parse(s, today))
            assertNull("派工搶走「$s」", DispatchTrigger.parse(s))
            assertNull("查單搶走「$s」", DispatchTrigger.statusQuery(s))
            assertFalse("派工清單搶走「$s」", DispatchTrigger.listQuery(s))
            assertNull("指令模式開關搶走「$s」", CommandRules.modeSwitchCommand(s))
            assertNull("導航搶走「$s」", Places.goTo(s))
        }
        // 「利姆路」開頭本來會被當成派工觸發詞，所以語音總機要排在 DispatchTrigger.parse 之前
        assertTrue(DispatchTrigger.parse("利姆路專案做到哪") != null)
        assertQuery("利姆路專案做到哪", Kind.LATEST, "利姆路")
        assertQuery("利姆路現在的進度", Kind.LATEST, "利姆路")
    }

    // ---- HTTP 回應 → 要唸的話 ----
    @Test fun speechFromResponse() {
        assertEquals("目前沒封存的對話有 969 個。", SessionBridgeClient.speechFor(200, """{"ok":true,"speak":"目前沒封存的對話有 969 個。","total":969}"""))
        // 錯誤也是 HTTP 200＋ok:false，照樣唸 speak
        assertEquals("找不到「火星」的對話。", SessionBridgeClient.speechFor(200, """{"ok":false,"speak":"找不到「火星」的對話。","error":"not_found"}"""))
        assertEquals(SessionBridgeClient.FORBIDDEN_SPEECH, SessionBridgeClient.speechFor(403, "forbidden"))
        assertEquals("語音總機回應異常（HTTP 500）。", SessionBridgeClient.speechFor(500, ""))
        assertEquals("語音總機的回應看不懂。", SessionBridgeClient.speechFor(200, "<html>"))
        assertEquals(SessionBridgeClient.EMPTY_SPEECH, SessionBridgeClient.speechFor(200, """{"ok":true}"""))
        assertEquals(SessionBridgeClient.EMPTY_SPEECH, SessionBridgeClient.speechFor(200, """{"ok":true,"speak":null}"""))
        assertEquals("第一句。 第二句。", SessionBridgeClient.speechFor(200, """{"ok":true,"speak":"第一句。\n\n第二句。"}"""))
        val long = SessionBridgeClient.speechFor(200, """{"ok":true,"speak":"${"字".repeat(1000)}"}""")
        assertEquals(SessionBridgeClient.MAX_SPEECH + 2, long.length)
    }

    @Test fun speechFromConnectionError() {
        assertEquals(SessionBridgeClient.OFFLINE_SPEECH, SessionBridgeClient.speechForError(SocketTimeoutException("timeout")))
        assertEquals(SessionBridgeClient.OFFLINE_SPEECH, SessionBridgeClient.speechForError(UnknownHostException("desktop")))
        assertEquals(SessionBridgeClient.OFFLINE_SPEECH, SessionBridgeClient.speechForError(java.net.ConnectException("refused")))
        assertEquals(SessionBridgeClient.BAD_URL_SPEECH, SessionBridgeClient.speechForError(java.net.MalformedURLException("no protocol")))
    }

    @Test fun clientWithFakeTransport() = runBlocking {
        val seen = mutableListOf<Pair<String, Int>>()
        val logs = mutableListOf<String>()
        val client = SessionBridgeClient(
            baseUrl = { " https://bridge.test:8781/ " },
            transport = { url, timeout ->
                seen += url to timeout
                SessionBridgeClient.HttpResult(200, """{"ok":true,"speak":"語音總控有 12 個對話。"}""")
            },
            onLog = { logs += it },
        )
        assertEquals("語音總控有 12 個對話。", client.ask(q("找一下語音總控的對話")!!))
        assertEquals("https://bridge.test:8781/sessions?q=%E8%AA%9E%E9%9F%B3%E7%B8%BD%E6%8E%A7", seen[0].first)
        assertEquals(8_000, seen[0].second)
        // 紀錄只能有種類、狀態、耗時，不能有查詢內容或回應內容（隱私）
        assertTrue(logs.single().startsWith("SEARCH HTTP 200 "))
        assertFalse(logs.any { it.contains("語音總控") })

        val offline = SessionBridgeClient({ "https://bridge.test" }, { _, _ -> throw SocketTimeoutException("8s") }, { logs += it })
        assertEquals(SessionBridgeClient.OFFLINE_SPEECH, offline.ask(q("有幾個對話")!!))
        assertTrue(logs.last().startsWith("STATS 連線失敗 SocketTimeoutException"))

        val denied = SessionBridgeClient({ "https://bridge.test" }, { _, _ -> SessionBridgeClient.HttpResult(403, "") })
        assertEquals(SessionBridgeClient.FORBIDDEN_SPEECH, denied.health())
    }
}
