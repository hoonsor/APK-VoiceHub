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
import tw.hoonsor.voicehub.bridge.SessionBridgePick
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
            // 太空泛、沒有專案名稱（「目前進度」「現在狀況」v0.40.0 起改成問目前對話，見 SessionBridgeSwitchTest）
            "進度如何",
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

    // ======== v0.36.0：語音清單、反問第幾個 ========

    @Test fun listAdd() {
        // 〈X〉是「這個／剛剛那個／這個對話」或空白：不帶 q（電腦端用剛剛查到的那個）
        assertQuery("把這個對話加進語音清單", Kind.LIST_ADD)
        assertQuery("加到語音清單", Kind.LIST_ADD)
        assertQuery("把剛剛那個加進語音清單", Kind.LIST_ADD)
        assertQuery("這個加入語音清單", Kind.LIST_ADD)
        assertQuery("幫我把剛剛查到的對話加進語音清單。", Kind.LIST_ADD)
        assertQuery("加入語音清單", Kind.LIST_ADD)
        // 有名稱
        assertQuery("把語音總控加進語音清單", Kind.LIST_ADD, "語音總控")
        assertQuery("語音總控的對話加入語音清單", Kind.LIST_ADD, "語音總控")
        assertQuery("把海報工坊專案加到語音清單裡", Kind.LIST_ADD, "海報工坊")
        assertQuery("語音清單加入利姆路", Kind.LIST_ADD, "利姆路")
        assertEquals("/voice-list/add", q("把這個對話加進語音清單")!!.path)
        assertEquals("/voice-list/add?q=%E8%AA%9E%E9%9F%B3%E7%B8%BD%E6%8E%A7", q("把語音總控加進語音清單")!!.path)
        // 反例：沒講語音清單、或是別的清單
        assertNull(q("把這個加進購物清單"))
        assertNull(q("加到清單"))
        assertNull(q("把這個對話加進去"))
    }

    @Test fun listRemove() {
        assertQuery("把這個從語音清單移除", Kind.LIST_REMOVE)
        assertQuery("從語音清單拿掉", Kind.LIST_REMOVE)
        assertQuery("把剛剛那個從語音清單刪掉", Kind.LIST_REMOVE)
        assertQuery("把語音總控從語音清單移除", Kind.LIST_REMOVE, "語音總控")
        assertQuery("海報工坊移出語音清單", Kind.LIST_REMOVE, "海報工坊")
        assertQuery("從語音清單移除利姆路", Kind.LIST_REMOVE, "利姆路")
        assertQuery("從語音清單刪掉海報工坊的對話", Kind.LIST_REMOVE, "海報工坊")
        assertEquals("/voice-list/remove", q("從語音清單拿掉")!!.path)
        assertEquals("/voice-list/remove?q=%E5%88%A9%E5%A7%86%E8%B7%AF", q("從語音清單移除利姆路")!!.path)
        assertNull(q("從購物清單移除牛奶"))
        assertNull(q("把鬧鐘刪掉"))
    }

    @Test fun listShow() {
        assertQuery("語音清單有哪些", Kind.LIST_SHOW)
        assertQuery("唸一下語音清單", Kind.LIST_SHOW)
        assertQuery("語音清單裡有什麼？", Kind.LIST_SHOW)
        assertQuery("看語音清單", Kind.LIST_SHOW)
        assertQuery("我的語音清單有哪些對話", Kind.LIST_SHOW)
        assertQuery("查一下語音清單", Kind.LIST_SHOW)
        assertEquals("/voice-list", q("語音清單有哪些")!!.path)
        // 包含封存不適用語音清單，不送 include_archived
        assertEquals("/voice-list", q("語音清單有哪些，包含封存")!!.path)
        assertNull(q("購物清單有哪些"))
        assertNull(q("待辦清單裡有什麼"))
    }

    @Test fun pickPhrases() {
        val cases = mapOf(
            "第一個" to 1, "第二個" to 2, "第三個" to 3, "第1個" to 1, "第 2 個" to 2,
            "1號" to 1, "一號" to 1, "五號" to 5, "第一" to 1, "前者" to 1, "後者" to 2,
            "就第一個" to 1, "選第二個" to 2, "第二個吧" to 2, "我選第三個。" to 3, "第一個對話" to 1,
        )
        for ((s, n) in cases) assertEquals("「$s」", n, SessionBridgeTrigger.pick(s))
        for (s in listOf("第六個", "6號", "第十個", "第一名", "一號單進度", "第一個行程", "打開第一個", "確定", "好", "")) {
            assertNull("「$s」不是選第幾個", SessionBridgeTrigger.pick(s))
        }
        // 平常（沒有待選）parse 絕不回 PICK
        for (s in listOf("第一個", "第二個", "1號", "前者", "後者", "選第二個")) assertNull("「$s」沒有待選時不該命中", q(s))
    }

    @Test fun pickState() {
        var now = 1_000_000L
        val pick = SessionBridgePick { now }
        // 沒有待選：「第一個」回 null
        assertNull(pick.take("第一個"))
        // 待選中：命中並清掉
        pick.arm()
        assertTrue(pick.active)
        val r = pick.take("第二個")!!
        assertEquals(Kind.PICK, r.kind)
        assertEquals(2, r.n)
        assertEquals("/sessions/pick?n=2", r.path)
        assertFalse(pick.active)
        assertNull("打完就清掉", pick.take("第一個"))
        // 待選中說別的話：不命中、而且待選清掉
        pick.arm()
        assertNull(pick.take("明天有什麼行程"))
        assertNull("說了別的話後待選已清掉", pick.take("第一個"))
        // 過期（2 分鐘）後回 null
        pick.arm()
        now += SessionBridgePick.WINDOW_MS - 1
        assertTrue(pick.active)
        now += 1
        assertFalse(pick.active)
        assertNull("過期後不能再選", pick.take("第一個"))
        // 1～5 以外不算
        pick.arm()
        assertNull(pick.take("第六個"))
    }

    @Test fun ambiguousResponse() {
        val body = """{"ok":false,"error":"ambiguous","candidates":[{"n":1,"id":"a","title":"A","project":"p"},{"n":2,"id":"b","title":"B","project":"p"}],"speak":"你是說第一個「A」，還是第二個「B」？說第幾個就好。"}"""
        val a = SessionBridgeClient.answerFor(200, body)
        assertTrue(a.awaitingPick)
        assertEquals("你是說第一個「A」，還是第二個「B」？說第幾個就好。", a.speech)
        assertTrue(SessionBridgeClient.answerFor(200, """{"ok":false,"error":"bad_pick","speak":"只有 2 個可以選。"}""").awaitingPick)
        assertFalse(SessionBridgeClient.answerFor(200, """{"ok":false,"error":"no_pending","speak":"現在沒有要選的。"}""").awaitingPick)
        assertFalse(SessionBridgeClient.answerFor(200, """{"ok":true,"speak":"好了。"}""").awaitingPick)
        assertFalse(SessionBridgeClient.answerFor(500, body).awaitingPick)
        assertFalse(SessionBridgeClient.answerFor(200, "<html>").awaitingPick)
        // ambiguous 卻沒有 speak：沒有問句可回答，不進待選
        assertFalse(SessionBridgeClient.answerFor(200, """{"ok":false,"error":"ambiguous"}""").awaitingPick)
    }

    @Test fun clientPickFlow() = runBlocking {
        val seen = mutableListOf<String>()
        val logs = mutableListOf<String>()
        var body = """{"ok":false,"error":"ambiguous","speak":"你是說第一個還是第二個？"}"""
        val client = SessionBridgeClient({ "https://bridge.test" }, { url, _ -> seen += url; SessionBridgeClient.HttpResult(200, body) }, { logs += it })
        val first = client.askForAnswer(q("語音總控現在做到哪")!!)
        assertTrue(first.awaitingPick)
        body = """{"ok":true,"speak":"語音總控最新回應：好了。"}"""
        val second = client.askForAnswer(SessionBridgeTrigger.Query(Kind.PICK, n = 1))
        assertFalse(second.awaitingPick)
        assertEquals("https://bridge.test/sessions/pick?n=1", seen.last())
        client.ask(q("把這個對話加進語音清單")!!)
        assertEquals("https://bridge.test/voice-list/add", seen.last())
        client.ask(q("從語音清單移除利姆路")!!)
        assertEquals("https://bridge.test/voice-list/remove?q=%E5%88%A9%E5%A7%86%E8%B7%AF", seen.last())
        // 紀錄只有種類，沒有內容
        assertTrue(logs[1].startsWith("PICK HTTP 200 "))
        assertTrue(logs[2].startsWith("LIST_ADD HTTP 200 "))
        assertFalse(logs.any { it.contains("利姆路") || it.contains("語音總控") })
    }

    /** 新句型不能吃掉既有指令（PICK 在沒有待選時本來就不判斷） */
    @Test fun newPhrasesDoNotStealExistingCommands() {
        val others = listOf(
            "明天有什麼行程",
            "早上七點半叫我",
            "派工，把語音清單功能加進語音總控",
            "專案規劃，我想做一個語音清單管理工具",
            "查一下天氣",
            "媒體音量調到三十",
            "打開手電筒",
            "我的派工單有哪些",
            "把明天的考績會改到三點",
            "購物清單加入牛奶",
            "第一個",
            "後者",
        )
        for (s in others) assertNull("「$s」不該被語音總機接走，結果 ${q(s)}", q(s))
        // 反過來：新句型不會被既有本機規則搶走
        val today = LocalDate.of(2026, 12, 13)
        for (s in listOf("把這個對話加進語音清單", "從語音清單移除利姆路", "語音清單有哪些", "唸一下語音清單", "加到語音清單")) {
            assertNull("FastPath 搶走「$s」", FastPath.match(s))
            assertNull("方格句型搶走「$s」", GridPhrase.match(s))
            assertNull("行事曆搶走「$s」", CalendarTrigger.parse(s, today))
            assertNull("派工搶走「$s」", DispatchTrigger.parse(s))
            assertNull("查單搶走「$s」", DispatchTrigger.statusQuery(s))
            assertFalse("派工清單搶走「$s」", DispatchTrigger.listQuery(s))
            assertNull("指令模式開關搶走「$s」", CommandRules.modeSwitchCommand(s))
            assertNull("導航搶走「$s」", Places.goTo(s))
        }
    }

    // ======== v0.38.0：專案規劃直接請電腦 A 開新專案（POST /projects/open） ========

    private val openOk = """{"ok":true,"project":"109-喝水提醒","path":"D:\\01-Project\\109-喝水提醒","url":"https://claude.ai/code/session_xxx","speak":"已開好 109 號喝水提醒，Claude 正在整理你的想法，我在 Claude App 打開它。"}"""

    @Test fun openResultSuccess() {
        val r = SessionBridgeClient.openResultFor(200, openOk)
        assertTrue(r.ok)
        assertTrue(r.reachable)
        assertEquals("https://claude.ai/code/session_xxx", r.url)
        assertEquals("已開好 109 號喝水提醒，Claude 正在整理你的想法，我在 Claude App 打開它。", r.speech)
        assertEquals(SessionBridgeClient.OpenRoute.OPEN_URL, SessionBridgeClient.routeFor(r))
        // 成功但沒給 speak：唸預設句
        val bare = SessionBridgeClient.openResultFor(200, """{"ok":true,"url":"https://claude.ai/code/s"}""")
        assertEquals(SessionBridgeClient.OPEN_DONE_SPEECH, bare.speech)
        // 成功但沒網址（或 null／空白）：只唸，不開
        for (body in listOf("""{"ok":true,"speak":"好了。"}""", """{"ok":true,"url":null,"speak":"好了。"}""", """{"ok":true,"url":" ","speak":"好了。"}""")) {
            val r2 = SessionBridgeClient.openResultFor(200, body)
            assertNull(body, r2.url)
            assertEquals(body, SessionBridgeClient.OpenRoute.SPEAK, SessionBridgeClient.routeFor(r2))
        }
    }

    @Test fun openResultFailureStaysOnComputer() {
        for (err in listOf("cli_logged_out", "start_failed", "too_many", "bad_idea")) {
            val r = SessionBridgeClient.openResultFor(200, """{"ok":false,"error":"$err","speak":"電腦端說：$err"}""")
            assertFalse(r.ok)
            assertTrue(r.reachable)
            assertEquals(err, r.error)
            assertNull(r.url)
            assertEquals("電腦端說：$err", r.speech)
            // 連得到但失敗：只唸，不退回收件匣
            assertEquals(SessionBridgeClient.OpenRoute.SPEAK, SessionBridgeClient.routeFor(r))
        }
        // ok=false 卻給了網址：不打開
        val odd = SessionBridgeClient.openResultFor(200, """{"ok":false,"error":"start_failed","url":"https://claude.ai/code/x","speak":"失敗"}""")
        assertNull(odd.url)
        assertEquals(SessionBridgeClient.OpenRoute.SPEAK, SessionBridgeClient.routeFor(odd))
        // 看不懂的 2xx：連得到，只唸
        val garbled = SessionBridgeClient.openResultFor(200, "<html>")
        assertTrue(garbled.reachable)
        assertEquals(SessionBridgeClient.OpenRoute.SPEAK, SessionBridgeClient.routeFor(garbled))
    }

    @Test fun openResult403AndHttpErrors() {
        val denied = SessionBridgeClient.openResultFor(403, "forbidden")
        assertTrue(denied.reachable)
        assertEquals(SessionBridgeClient.FORBIDDEN_SPEECH, denied.speech)
        assertEquals(SessionBridgeClient.OpenRoute.SPEAK, SessionBridgeClient.routeFor(denied))
        // 404（電腦端還沒有這個 API）：沒處理，退回收件匣
        val missing = SessionBridgeClient.openResultFor(404, "")
        assertFalse(missing.reachable)
        assertEquals(SessionBridgeClient.OpenRoute.FALLBACK_INBOX, SessionBridgeClient.routeFor(missing))
        // 5xx：電腦端可能做到一半，不退回收件匣（避免同一個想法開兩個專案）
        for (code in listOf(500, 502)) {
            val r = SessionBridgeClient.openResultFor(code, "")
            assertTrue(r.reachable)
            assertEquals(SessionBridgeClient.OpenRoute.SPEAK, SessionBridgeClient.routeFor(r))
        }
    }

    @Test fun openBodyEncodesChineseAndQuotes() {
        val idea = "做一個\"喝水\"提醒，記錄 2 公升\\天\n第二行"
        val body = SessionBridgeClient.openBody(idea)
        assertEquals(idea, org.json.JSONObject(body).getString("idea"))
        assertEquals(1, org.json.JSONObject(body).length())
        assertTrue(body.contains("\\\"喝水\\\""))
    }

    @Test fun openProjectWithFakePost() = runBlocking {
        val seen = mutableListOf<Triple<String, String, Int>>()
        val logs = mutableListOf<String>()
        val client = SessionBridgeClient(
            baseUrl = { " https://bridge.test:8781/ " },
            transport = { _, _ -> error("不該用 GET") },
            onLog = { logs += it },
            post = { url, body, timeout -> seen += Triple(url, body, timeout); SessionBridgeClient.HttpResult(200, openOk) },
        )
        val r = client.openProject("喝水提醒 \"APP\"")
        assertTrue(r.ok)
        assertEquals("https://claude.ai/code/session_xxx", r.url)
        assertEquals("https://bridge.test:8781/projects/open", seen.single().first)
        assertEquals("喝水提醒 \"APP\"", org.json.JSONObject(seen.single().second).getString("idea"))
        assertFalse("不能加【專案規劃】前綴", seen.single().second.contains(DispatchTrigger.PLANNING_PREFIX))
        assertEquals(60_000, seen.single().third)
        // 紀錄只能有狀態與耗時，不能有想法內容
        assertTrue(logs.single().startsWith("OPEN HTTP 200 "))
        assertFalse(logs.any { it.contains("喝水") })
    }

    @Test fun openProjectTimeoutAndConnectionFailure() = runBlocking {
        val logs = mutableListOf<String>()
        for (e in listOf(SocketTimeoutException("45s"), java.net.ConnectException("refused"), UnknownHostException("desktop"))) {
            val client = SessionBridgeClient({ "https://bridge.test" }, onLog = { logs += it }, post = { _, _, _ -> throw e })
            val r = client.openProject("喝水提醒")
            assertFalse(r.reachable)
            assertFalse(r.ok)
            assertNull(r.url)
            assertEquals(SessionBridgeClient.OpenRoute.FALLBACK_INBOX, SessionBridgeClient.routeFor(r))
        }
        assertTrue(logs.first().startsWith("OPEN 連線失敗 SocketTimeoutException"))
        // 請求已送出、等回應逾時：電腦可能還在開，只唸提示、不退回收件匣
        val slow = SessionBridgeClient({ "https://bridge.test" },
            post = { _, _, _ -> throw SessionBridgeClient.SentNoReply(SocketTimeoutException("60s")) }).openProject("喝水提醒")
        assertTrue(slow.reachable)
        assertEquals(SessionBridgeClient.OPEN_PENDING_SPEECH, slow.speech)
        assertEquals(SessionBridgeClient.OpenRoute.SPEAK, SessionBridgeClient.routeFor(slow))
        val denied = SessionBridgeClient({ "https://bridge.test" }, post = { _, _, _ -> SessionBridgeClient.HttpResult(403, "") }).openProject("x")
        assertTrue(denied.reachable)
        assertEquals(SessionBridgeClient.OpenRoute.SPEAK, SessionBridgeClient.routeFor(denied))
    }

    @Test fun fallbackPayloadKeepsPlanningPrefix() {
        // 退回收件匣時照舊加【專案規劃】
        assertEquals("【專案規劃】喝水提醒", DispatchTrigger.Request("喝水提醒", planning = true).payload)
        assertTrue(SessionBridgeClient.OPEN_FALLBACK_SPEECH.contains("派工收件匣"))
    }
}
