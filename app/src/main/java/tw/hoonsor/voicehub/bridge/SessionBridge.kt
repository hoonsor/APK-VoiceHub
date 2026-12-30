package tw.hoonsor.voicehub.bridge

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import tw.hoonsor.voicehub.agent.OfflineParser
import tw.hoonsor.voicehub.dispatch.DispatchTrigger
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 語音總機（session-bridge）：用說的查電腦 A 上 Claude 對話的狀況。
 * 電腦端服務在 40-利姆路／session-bridge，契約：D:\01-Project\40-利姆路\session-bridge\contract.json
 *
 * 原則：
 * - 句型在手機上用固定規則判斷，不經 AI（[SessionBridgeTrigger]）。
 * - 回應只唸伺服器給的 speak；speak 可能含公務內容，**只能用手機內建 TTS 唸**，
 *   不可送進 MiniMax／Groq 等雲端 AI、不可用雲端語音、不可寫進會上傳的紀錄（契約 privacy／D3）。
 *   所以這裡不呼叫任何 Log；要記紀錄只能記查詢種類、HTTP 狀態與耗時（見 [SessionBridgeClient.onLog]）。
 */
object SessionBridgeTrigger {
    /**
     * 「好了嗎」「現在可以回覆我了嗎」「結果呢」「再問一次」：剛問完電腦 A 之後的重問（短期記憶，倬 2026-12-15）。
     * 只認短句，句子裡有別的內容（例如「好了嗎，幫我定鬧鐘」）就不算。
     */
    fun isRetry(utterance: String): Boolean {
        val t = utterance.replace(Regex("[\\s，。？！、,.?!~～]"), "")
        if (t.isEmpty() || t.length > 14) return false
        return RETRY.matches(t)
    }

    private val RETRY = Regex(
        "^(那|所以|那現在|現在|請|那你)?" +
            "(好了|可以了|可以(回覆|回答|回應|回)(我)?了|(它|他|電腦)?(回覆|回應|回)了|有(回覆|回應|結果|消息)了?|" +
            "結果(呢|如何|怎樣)|再(問|試|查|唸)(一次|一下|一遍)?|重新(問|查)(一次)?|然後呢|怎麼樣了|呢|好了沒)" +
            "(嗎|沒|沒有|呢|吧)?$",
    )


    /**
     * LIST_SHOW／LIST_ADD／LIST_REMOVE：語音清單（查看、加入、移除）。
     * PICK：回答「你是說第一個還是第二個？」，只有 [SessionBridgePick] 在待選期間才會判斷（[pick]），[parse] 不會回 PICK。
     * STATUS：「目前狀況」「它做到哪了」→ GET /sessions/status（keyword 空白＝目前對話；只讀，不傳訊息給對話）。
     * OPEN：「打開〈X〉視窗」→ GET /sessions/open（回 url，由 Orchestrator 打開 Claude App），由 [command] 產生。
     */
    enum class Kind { SEARCH, LATEST, STATS, TOP, LIST_SHOW, LIST_ADD, LIST_REMOVE, PICK, STATUS, OPEN }

    /**
     * [keyword] SEARCH／LATEST 一定有；LIST_ADD／LIST_REMOVE 沒有時＝「剛剛查到的那個對話」。
     * [includeArchived] 是句子裡有「包含封存」；[n] 只有 PICK 有（1～5）。
     */
    data class Query(val kind: Kind, val keyword: String? = null, val includeArchived: Boolean = false, val n: Int? = null) {
        /** 要打的路徑（含查詢字串） */
        val path: String
            get() {
                val params = mutableListOf<String>()
                keyword?.let { params += "q=" + enc(it) }
                // status／open 的 q 空白＝目前對話：明確帶 q=（契約 v0.5.0）
                if (keyword == null && (kind == Kind.STATUS || kind == Kind.OPEN)) params += "q="
                n?.let { params += "n=$it" }
                // 只有 /sessions、/sessions/latest、/stats 的契約有 include_archived
                if (includeArchived && kind in ARCHIVABLE) params += "include_archived=true"
                val base = when (kind) {
                    Kind.SEARCH -> "/sessions"
                    Kind.LATEST -> "/sessions/latest"
                    Kind.STATS -> "/stats"
                    Kind.TOP -> "/sessions/top"
                    Kind.LIST_SHOW -> "/voice-list"
                    Kind.LIST_ADD -> "/voice-list/add"
                    Kind.LIST_REMOVE -> "/voice-list/remove"
                    Kind.PICK -> "/sessions/pick"
                    Kind.STATUS -> "/sessions/status"
                    Kind.OPEN -> "/sessions/open"
                }
                return if (params.isEmpty()) base else base + "?" + params.joinToString("&")
            }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

        private companion object {
            val ARCHIVABLE = setOf(Kind.SEARCH, Kind.LATEST, Kind.STATS)
        }
    }

    /** 去掉空白與標點（語音轉文字常會亂加）；英文轉小寫 */
    private val punct = Regex("[\\s，。、！？!?,.；;：:「」『』\"'…～~（）()]+")
    private val polite = Regex("^(?:請你|請|麻煩你|麻煩|嘿|欸|喂)?(?:幫我|替我|給我)?")
    /** 統計、最常用這兩種句子前面可以加「看一下」「告訴我」 */
    private val lookPrefix = Regex("^(?:看|查|問|告訴我|跟我說)(?:一下)?")
    private val tail = Regex("(?:呢|嗎|啊|呀|喔|哦|啦|吧)+$")

    /** 「包含封存」「含封存的」「連封存的也算」「包括封存對話」 */
    private val archived = Regex("(?:包含|包括|含|連同|連)(?:已)?封存(?:的)?(?:對話)?(?:也算|也要|也查|也一起|在內)?")

    private const val WORK = "(?:正在|在)(?:工作|跑|忙|進行|執行)(?:中)?"
    private const val WHO = "(?:我|電腦a|克勞德|claude)?(?:的|上的|裡的)?"

    // ---- 統計（/stats） ----
    private val stats = listOf(
        // 「現在總共有幾個對話」「目前有多少對話在工作」「電腦A有幾個對話」
        Regex("^$WHO(?:現在|目前)?(?:總共|一共|全部)?(?:有)?(?:幾個|多少個?)(?:claude|克勞德)?對話(?:$WORK)?$"),
        // 「有哪些在工作」「有哪些對話在工作」「哪些對話正在跑」
        Regex("^$WHO(?:現在|目前)?(?:有)?(?:哪些|哪幾個|幾個)(?:對話)?$WORK$"),
        // 「對話總共有幾個」「claude對話有幾個」
        Regex("^$WHO(?:現在|目前)?(?:claude|克勞德)?對話(?:現在|目前)?(?:總共|一共)?(?:有)?(?:幾個|多少個?)(?:$WORK)?$"),
        // 「對話統計」「claude對話總覽」
        Regex("^$WHO(?:claude|克勞德)?對話(?:統計|總覽|概況)$"),
    )

    // ---- 最常用的對話（/sessions/top） ----
    private val top = Regex(
        "^(?:我)?(?:最近|這幾天|這禮拜|這週|這周)?最常(?:用|開|講話|聊)的(?:那個|那一個)?(?:claude|克勞德)?對話" +
            "(?:的)?(?:最新(?:的|一則|一個)?(?:回應|回覆|訊息)|(?:現在|目前)?(?:做到哪(?:裡|了|一步)?|進度|狀況|說了什麼|講了什麼|回了什麼))?" +
            "(?:是什麼|是啥|是)?$",
    )

    // ---- 某專案最新回應（/sessions/latest） ----
    private const val LATEST_TAIL =
        "(?:做到哪(?:裡|了|一步|邊)?|進度(?:如何|怎樣|怎麼樣|到哪|到哪了)?|狀況(?:如何|怎樣|怎麼樣)?|" +
            "最新(?:的|一則|一個)?(?:回應|回覆|訊息)(?:是什麼|是啥|是)?|最新(?:狀況|進度))"
    private val latest = listOf(
        // 「語音總控現在做到哪」「利姆路專案的進度」「看一下語音總控的最新回應」
        Regex("^(?:看|查|問|找)?(?:一下)?(.+?)(?:現在|目前)?$LATEST_TAIL$"),
        // 「語音總控專案現在怎麼樣了」：只有明講「專案」時才接受「怎麼樣」（避免「天氣怎麼樣」）
        Regex("^(?:看|查|問)?(?:一下)?(.+?專案)(?:現在|目前)?(?:怎麼樣|怎樣|如何)(?:了)?$"),
    )

    // ---- 目前對話的狀況（/sessions/status，q 空白） ----
    /** 指「目前對話」的說法 */
    private const val CURRENT = "(?:它|這個對話|目前的?對話|現在的?對話)"
    private const val STATUS_WORD =
        "(?:狀況|進度|狀態|做到哪(?:裡|了|一步|邊)?|在做什麼|在忙什麼|在幹嘛|最新(?:的)?(?:回應|回覆|訊息|狀況|進度))(?:如何|怎樣|怎麼樣)?(?:了)?"
    private val status = listOf(
        // 「它做到哪了」「這個對話的最新回應」「它現在的狀況」
        Regex("^$CURRENT(?:的)?(?:現在|目前)?(?:的)?$STATUS_WORD$"),
        // 「目前狀況」「現在進度」「目前的狀況如何」：一定要有「現在／目前」（「進度如何」太空泛，不收）
        Regex("^(?:現在|目前)(?:的)?(?:狀況|進度|狀態)(?:如何|怎樣|怎麼樣)?$"),
    )

    // ---- 找專案的對話（/sessions） ----
    private val search = listOf(
        // 「找一下語音總控的對話」「查一下利姆路專案」「搜尋語音總控相關的對話」「列出利姆路的對話」
        Regex("^(?:搜尋|查詢|列出|找|查|搜|看)(?:一下)?(.+?)(?:專案)?(?:的|相關的?)?(?:對話|那些對話)$"),
        Regex("^(?:搜尋|查詢|列出|找|查|搜|看)(?:一下)?(.+?專案)$"),
        // 「語音總控有哪些對話」「利姆路專案有幾個對話」
        Regex("^(.+?)(?:專案)?(?:的)?(?:有)?(?:哪些|幾個|多少)對話$"),
    )

    /** 不會是專案名稱的關鍵字：避免吃掉行程、電量、天氣、派工這類既有指令 */
    private val notProject = Regex(
        "行程|行事曆|鬧鐘|計時|倒數|電池|電量|天氣|交通|路況|塞車|下載|更新|網路|派工|工單|音量|手電筒|" +
            "上傳|待辦|購物|包裹|訂單|外送|股票|股市|新聞|比賽|考試|成績|身體|健康|心情|今天|明天|昨天|後天",
    )
    /** 清掉後就沒東西的字（「現在有幾個對話」這種不能當關鍵字「現在」） */
    private val emptyWords = Regex("^(?:現在|目前|總共|一共|全部|我|你|最近|這個|那個|有|的|對話|專案|它|他|這|那)+$")

    // ---- 語音清單（/voice-list） ----
    private const val LIST = "(?:我的)?語音清單(?:裡面|裡|中|內)?"
    private const val ADD_VERB = "(?:加進去|加進|加入|加到|放進|放到|新增到|新增進|加)"
    private const val REMOVE_VERB = "(?:移除|移掉|拿掉|拿走|刪掉|刪除|去掉|移出去|移出|拿出去|拿出)"
    private val listShow = Regex(
        // 「語音清單有哪些」「唸一下語音清單」「語音清單裡有什麼」「看語音清單」「語音清單」
        "^(?:唸|念|讀|看|查|列出|播)?(?:一下)?(?:現在|目前)?${LIST}(?:現在|目前)?(?:有)?(?:哪些|什麼|啥|幾個|的內容|內容|是什麼)?(?:對話)?$",
    )
    private val listAdd = listOf(
        // 「把〈X〉加進語音清單」「〈X〉加入語音清單」「加到語音清單」
        Regex("^(?:把|將)?(.*?)$ADD_VERB$LIST(?:去|裡去)?$"),
        // 「語音清單加入〈X〉」
        Regex("^(?:在)?${LIST}(?:加入|加上|新增)(.*)$"),
    )
    private val listRemove = listOf(
        // 「把〈X〉從語音清單移除」「〈X〉從語音清單拿掉」
        Regex("^(?:把|將)?(.*?)從$LIST$REMOVE_VERB$"),
        // 「〈X〉移出語音清單」
        Regex("^(?:把|將)?(.*?)(?:移出|移除出|拿出|移除)$LIST$"),
        // 「從語音清單移除〈X〉」
        Regex("^從$LIST$REMOVE_VERB(.*)$"),
    )
    /** 指「剛剛查到的那個對話」的說法（含空白）：不帶 q，由電腦端用上一次查到的對話 */
    private val deictic = Regex("^(?:剛剛|剛才|方才|現在|上一個|最後)?(?:查到|找到|說|講|問)?(?:的)?(?:這個|那個|這一個|那一個|這|那|它|個)?(?:對話)?$")

    // ---- 待選時回答第幾個（/sessions/pick） ----
    private val pickPrefix = Regex("^(?:那就|就是|就|我選|選|我要|要|是)")
    private val pickBody = Regex("^(?:第([一二三四五1-5])(?:個|項|筆)?|([一二三四五1-5])號|(前者)|(後者))(?:那個|那一個|的)?(?:對話)?$")

    fun normalize(s: String): String = s.lowercase().replace(punct, "")

    /**
     * 是語音總機的查詢就回 [Query]，不是回 null。
     * 要在 [DispatchTrigger.parse] 之前判斷（「利姆路專案做到哪」開頭是派工觸發詞「利姆路」），
     * 但派工查單、派工觸發詞開頭的句子（「利姆路」本身除外）一律讓給派工。
     */
    fun parse(utterance: String): Query? {
        val raw = utterance.trim()
        if (raw.isEmpty()) return null
        // 派工查單（「12 號單進度」「派工單有哪些」）讓給派工
        if (DispatchTrigger.statusQuery(raw) != null || DispatchTrigger.listQuery(raw)) return null
        var t = normalize(raw)
        val archivedFlag = archived.containsMatchIn(t)
        t = t.replace(archived, "")
        t = t.replace(polite, "").replace(tail, "")
        if (t.isEmpty() || t.length > 30) return null
        // 派工、專案規劃的觸發詞開頭讓給派工；只有「利姆路」本身可以當專案名稱（「利姆路專案做到哪」）
        val dispatch = DispatchTrigger.parse(t)
        if (dispatch != null && (dispatch.planning || !t.startsWith("利姆路") || t.startsWith("利姆路說"))) return null

        listQuery(t)?.let { return it }

        val bare = t.replace(lookPrefix, "")
        // 「目前狀況」「它做到哪了」：問目前對話（切換過的或剛剛提過的），要排在 latest 前面
        if (status.any { it.matches(bare) }) return Query(Kind.STATUS)
        if (top.matches(bare)) return Query(Kind.TOP, null, archivedFlag)
        if (stats.any { it.matches(bare) }) return Query(Kind.STATS, null, archivedFlag)
        for (r in latest) {
            val m = r.find(t) ?: continue
            keyword(m.groupValues[1], strict = true)?.let { return Query(Kind.LATEST, it, archivedFlag) }
        }
        for (r in search) {
            val m = r.find(t) ?: continue
            keyword(m.groupValues[1], strict = false)?.let { return Query(Kind.SEARCH, it, archivedFlag) }
        }
        return null
    }

    /** 語音清單的查看／加入／移除；不是回 null。[t] 已經 normalize、去客套詞 */
    private fun listQuery(t: String): Query? {
        if (!t.contains("語音清單")) return null
        if (listShow.matches(t)) return Query(Kind.LIST_SHOW)
        for (r in listRemove) {
            val m = r.find(t) ?: continue
            return listTarget(Kind.LIST_REMOVE, m.groupValues[1])
        }
        for (r in listAdd) {
            val m = r.find(t) ?: continue
            return listTarget(Kind.LIST_ADD, m.groupValues[1])
        }
        return null
    }

    /** 〈X〉是「這個／剛剛那個／這個對話」或空白 → 不帶 q；否則清成關鍵字，清不出來（亂講）就不算 */
    private fun listTarget(kind: Kind, raw: String): Query? {
        if (deictic.matches(raw)) return Query(kind)
        return keyword(raw, strict = false)?.let { Query(kind, it) }
    }

    /**
     * 「第一個」「選第二個」「2 號」「前者」「後者」→ 1～5；不是回 null。
     * **只能在待選期間呼叫**（[SessionBridgePick.take]），平常這些話要留給其他指令。
     */
    fun pick(utterance: String): Int? {
        val t = normalize(utterance.trim()).replace(polite, "").replace(tail, "").replace(pickPrefix, "")
        val m = pickBody.matchEntire(t) ?: return null
        val (num, num2, first, second) = m.destructured
        if (first.isNotEmpty()) return 1
        if (second.isNotEmpty()) return 2
        val d = num.ifEmpty { num2 }
        return when (d) {
            "一", "1" -> 1
            "二", "2" -> 2
            "三", "3" -> 3
            "四", "4" -> 4
            "五", "5" -> 5
            else -> null
        }
    }

    // ---- 接續對話（POST /sessions/message）：「跟〈對象〉說〈內容〉」「告訴〈對象〉〈內容〉」 ----

    /** 要傳給電腦 A 某個對話的一句話：[target] 對象（已清成關鍵字；空字串＝目前對話），[text] 內容（保留原話的標點） */
    data class Message(val target: String, val text: String)

    private val msgPolite = Regex("^(?:請你|請|麻煩你|麻煩|嘿|欸|喂)?(?:幫我|替我)?")
    private val msgPunct = "\\s，。、！？!?,.；;：:～~…\\-"
    private val msgLead = Regex("^[$msgPunct]+")
    /** 「跟〈對象〉說／講〈內容〉」（也接受「和」）；對象取到第一個「說」「講」為止 */
    private val msgSay = Regex("^(?:跟|和)(.+?)(?:說|講)(.*)$", RegexOption.DOT_MATCHES_ALL)
    /**
     * 「告訴〈對象〉〈內容〉」：中間沒有「說」，要靠「那個對話／對話／專案」或停頓（語音轉文字的逗號、空白）切開；
     * 切不開（「告訴語音總控把測試跑一遍」）就不算，免得把內容的前幾個字當成對象。
     */
    private val msgTell = Regex("^告訴(.+?)(那一?個對話|的對話|對話|專案|說|講|[$msgPunct]+)(.*)$", RegexOption.DOT_MATCHES_ALL)
    /** 對象是人稱（我／你／他…）就不是接續對話：「跟我說…」「跟你說…」「告訴我…」 */
    private val msgPerson = Regex("^(?:我|你|妳|您)")
    private val msgPersonExact = setOf("他", "她", "他們", "她們", "它們", "大家")
    /** 對象是「它／這個對話」＝目前對話（q 空白，v0.40.0）；「他／她」仍當成人，不送 */
    private val msgCurrent = Regex("^(?:它|這個對話|這個|這對話|目前的?對話|現在的?對話)$")
    /** 對象後面的「那個對話／那個」 */
    private val msgThat = Regex("那一?個(?=對話$|專案$|的對話$|$)")
    const val MAX_MESSAGE = 2000

    /**
     * 是「跟〈對象〉說〈內容〉」就回 [Message]，不是回 null。對象或內容空白、對象是人稱都不算。
     * 派工觸發詞（「跟利姆路說…」「告訴利姆路…」）讓給派工。「請〈對象〉〈內容〉」太容易誤觸，不做。
     */
    fun message(utterance: String): Message? {
        var t = utterance.trim().replace(msgLead, "")
        if (t.isEmpty()) return null
        if (DispatchTrigger.parse(t) != null) return null
        t = t.replace(msgPolite, "").replace(msgLead, "")
        if (DispatchTrigger.parse(t) != null) return null
        val (rawTarget, rawText) = msgSay.matchEntire(t)?.let { it.groupValues[1] to it.groupValues[2] }
            ?: msgTell.matchEntire(t)?.let { m ->
                // 切在「那個對話／專案」時把它補回對象，讓 keyword 判斷「明講了對話」；內容開頭的「說」去掉
                val marker = m.groupValues[2].takeIf { it.contains("對話") || it == "專案" }.orEmpty()
                (m.groupValues[1] + marker) to m.groupValues[3].replace(Regex("^[$msgPunct]*(?:說|講)"), "")
            }
            ?: return null
        val n = normalize(rawTarget)
        if (n.isEmpty() || msgPerson.containsMatchIn(n) || n in msgPersonExact) return null
        if (msgCurrent.matches(n)) {
            val text = rawText.replace(msgLead, "").trim()
            if (normalize(text).isEmpty() || text.length > MAX_MESSAGE) return null
            return Message("", text)
        }
        val target = keyword(n.replace(msgThat, ""), strict = true) ?: return null
        val text = rawText.replace(msgLead, "").trim()
        if (normalize(text).isEmpty() || text.length > MAX_MESSAGE) return null
        return Message(target, text)
    }

    // ---- 切換對話、打開視窗、暱稱（v0.40.0，電腦端 session-bridge v0.5.0） ----

    /** 切換、打開、暱稱這類「控制」指令（狀況查詢走 [parse] 的 [Kind.STATUS]） */
    sealed interface Command {
        /** 「切換至〈X〉視窗，〈後續〉」：POST /sessions/switch。[text] 只有 [Follow.MESSAGE] 有 */
        data class Switch(val target: String, val follow: Follow = Follow.NONE, val text: String? = null) : Command
        /** 「打開〈X〉視窗」：GET /sessions/open；[target] 空字串＝目前對話 */
        data class Open(val target: String) : Command
        /** 暱稱：POST /voice-list/alias；[target] 空字串＝目前對話（remove 時電腦端用 alias 本身找） */
        data class Alias(val target: String, val alias: String, val remove: Boolean) : Command
    }

    /** 切換後要做的事：NONE 只切換；STATUS 切換＋唸狀況（follow=status）；MESSAGE 切換後走接續對話確認流程 */
    enum class Follow { NONE, STATUS, MESSAGE }

    private val brackets = Regex("[【】「」『』《》〈〉<>\"'“”‘’]")
    private val switchLead = Regex("^(?:切換至|切換到|切到|換到)")
    /** 〈X〉後面的「視窗／對話」 */
    private val switchSuffix = Regex("^(?:的)?(?:對話視窗|視窗|對話)")
    /** 後續是狀況類：「告訴我目前狀況」「它做到哪了」「最新回應」「在做什麼」 */
    private val switchStatus = Regex(
        "^(?:告訴我|跟我說|說一下|看一下|看看|查一下|唸一下|念一下)?$CURRENT?(?:的)?(?:現在|目前)?(?:的)?$STATUS_WORD(?:呢|嗎|啊|呀|喔|吧)?[$msgPunct]*$",
    )
    /** 後續是「跟它說／告訴它〈內容〉」：切換的語境下「他／她」也是指那個視窗 */
    private val switchMsg = Regex("^(?:(?:跟|和)(?:它|他|她|這個對話)(?:說|講)|告訴(?:它|他|她|這個對話)(?:說|講)?)(.*)$", RegexOption.DOT_MATCHES_ALL)
    private val hasPause = Regex("[$msgPunct]")
    /**
     * 沒有「視窗／對話」結尾時，〈X〉不能是這些：避免搶走「切到下一首」「切換到靜音」「換到明天」「切到指令模式」這類指令。
     * 有明講「視窗／對話」就不檢查（暱稱可能剛好是這些字）。
     */
    private val notSwitchTarget = Regex(
        "模式|下一|上一|首|歌|音樂|頁|頻道|藍牙|wifi|網路|靜音|震動|響鈴|螢幕|橫向|直向|喇叭|耳機|擴音|聽筒|輸入法|英文|中文|注音|" +
            "桌面|主畫面|相機|鏡頭|夜間|深色|淺色|飛航|省電|點|格|^台|台$",
    )

    private val openRe = Regex("^(?:幫我|請|請你)?(?:打開|開啟|叫出|開)(.+?)(?:的)?(?:對話視窗|視窗|對話)$")
    /** 「打開〈X〉視窗」裡 X 不能是系統或本 APP 的東西（設定視窗、浮動視窗…），讓給一般指令 */
    private val notOpenTarget = Regex("設定|藍牙|wifi|網路|通知|浮動|懸浮|分割|子母|多工|相機|指令|點擊|方格|按鈕|面板|快捷|瀏覽器")
    private val currentTarget = Regex("^(?:它|它的|這個|這個的|這|目前|目前的|現在|現在的|這個對話|目前的?對話|現在的?對話)$")

    private const val SET_VERB = "(?:設成|設為|設定成|設定為|改成|改為|取成|取為|叫做|叫)"
    private val aliasSet = listOf(
        // 「把〈X〉的暱稱設成〈Y〉」「把它的暱稱改成〈Y〉」
        Regex("^(?:把|將)(.+?)(?:的)?暱稱$SET_VERB(.+)$"),
        // 「幫〈X〉加暱稱〈Y〉」「替〈X〉取一個暱稱叫〈Y〉」「給它加個暱稱〈Y〉」
        Regex("^(?:幫|替|給)(.+?)(?:加上|加|新增|取|設定|設)(?:一個|個)?暱稱(?:叫做|叫|為)?(.+)$"),
        // 「〈X〉的暱稱叫〈Y〉」（不收「是」：「它的暱稱是什麼」是問句）
        Regex("^(.+?)的暱稱$SET_VERB(.+)$"),
    )
    private val aliasRemove = listOf(
        // 「刪掉暱稱〈Y〉」「移除暱稱〈Y〉」
        Regex("^(?:刪掉|刪除|移除|拿掉|去掉|取消)暱稱(.+)$"),
        // 「把暱稱〈Y〉刪掉」
        Regex("^(?:把|將)?暱稱(.+?)(?:刪掉|刪除|移除|拿掉|去掉|取消)$"),
    )
    /** 暱稱本身不能是問句或代名詞 */
    private val badAlias = Regex("什麼|啥|哪|嗎|呢|幾|^(?:它|這個|那個|我|你|他|她)$")

    /**
     * 是切換／打開視窗／暱稱就回 [Command]，不是回 null。純函式。
     * 要排在 [message]、[parse] 之前；自訂語音指令完全符合時由 Orchestrator 讓給自訂指令。
     */
    fun command(utterance: String): Command? {
        var raw = utterance.trim().replace(msgLead, "")
        if (raw.isEmpty() || DispatchTrigger.parse(raw) != null) return null
        raw = raw.replace(msgPolite, "").replace(msgLead, "")
        if (raw.isEmpty() || DispatchTrigger.parse(raw) != null) return null
        switchLead.find(raw)?.let { return switchCommand(raw.substring(it.range.last + 1)) }
        val t = normalize(raw).replace(brackets, "").replace(polite, "").replace(tail, "")
        if (t.isEmpty() || t.length > 40) return null
        openCommand(t)?.let { return it }
        return aliasCommand(t)
    }

    /**
     * 「切換至」之後的部分 → [Command.Switch]。從最短的〈X〉開始試，後面接「視窗／對話」（可省）、停頓（可省）、
     * 然後是空白（只切換）、狀況類或「跟它說〈內容〉」；第一個說得通的切法就是答案。〈X〉裡有停頓就不算。
     */
    private fun switchCommand(body: String): Command.Switch? {
        val limit = minOf(body.length, 24)
        for (i in 1..limit) {
            val x = body.substring(0, i).replace(brackets, "")
            if (hasPause.containsMatchIn(x.trim())) return null
            var rest = body.substring(i)
            val suffix = switchSuffix.find(rest)
            val explicit = suffix != null
            if (suffix != null) rest = rest.substring(suffix.range.last + 1)
            rest = rest.replace(msgLead, "")
            val (follow, text) = when {
                rest.isEmpty() -> Follow.NONE to null
                switchStatus.matches(rest.lowercase()) -> Follow.STATUS to null
                else -> {
                    val mm = switchMsg.matchEntire(rest) ?: continue
                    val t = mm.groupValues[1].replace(msgLead, "").trim()
                    if (normalize(t).isEmpty() || t.length > MAX_MESSAGE) return null
                    Follow.MESSAGE to t
                }
            }
            val target = switchTarget(x, explicit) ?: return null
            return Command.Switch(target, follow, text)
        }
        return null
    }

    private fun switchTarget(x: String, explicit: Boolean): String? {
        val n = normalize(x)
        if (n.isEmpty() || n.length > 15 || n == "視窗" || n == "對話" || n == "對話視窗") return null
        if (!explicit && (notSwitchTarget.containsMatchIn(n) || notProject.containsMatchIn(n))) return null
        return keyword(n, strict = false)
    }

    private fun openCommand(t: String): Command.Open? {
        val m = openRe.matchEntire(t) ?: return null
        val x = m.groupValues[1]
        if (currentTarget.matches(x)) return Command.Open("")
        if (notOpenTarget.containsMatchIn(x)) return null
        return keyword(x, strict = false)?.let { Command.Open(it) }
    }

    private fun aliasCommand(t: String): Command.Alias? {
        if (!t.contains("暱稱")) return null
        for (r in aliasRemove) {
            val m = r.matchEntire(t) ?: continue
            return aliasName(m.groupValues[1])?.let { Command.Alias("", it, remove = true) }
        }
        for (r in aliasSet) {
            val m = r.matchEntire(t) ?: continue
            val alias = aliasName(m.groupValues[2]) ?: return null
            val x = m.groupValues[1]
            if (currentTarget.matches(x)) return Command.Alias("", alias, remove = false)
            return keyword(x, strict = false)?.let { Command.Alias(it, alias, remove = false) }
        }
        return null
    }

    private fun aliasName(raw: String): String? {
        val a = raw.replace(brackets, "").replace(tail, "")
        if (a.isEmpty() || a.length > 15 || badAlias.containsMatchIn(a)) return null
        return a
    }

    /**
     * 從句子裡抓出的專案／對話關鍵字；清理後是空的、太長或看起來不是專案名稱回 null。
     * [strict]：「進度」「狀況」這類結尾很常見（電池狀況、下載進度），沒明講「專案」「對話」時要過濾 [notProject]；
     * 「找一下…的對話」已經明講對話，不過濾（「鬧鐘 APP 的對話」要能查）。
     */
    internal fun keyword(raw: String, strict: Boolean): String? {
        val explicit = raw.contains("專案") || raw.contains("對話")
        var k = raw
        var prev: String
        do {
            prev = k
            k = k.replace(Regex("^(?:一下|關於|那個|這個|告訴我|跟我說|我的|我)"), "")
                .replace(Regex("(?:的對話|對話|專案|的|現在|目前)$"), "")
        } while (k != prev)
        if (k.isEmpty() || k.length > 15) return null
        if (emptyWords.matches(k)) return null
        if (strict && !explicit && notProject.containsMatchIn(k)) return null
        return k
    }
}

/**
 * 語音總機的 HTTP 用戶端。查詢連線與讀取 8 秒（狀況查詢、切換讀取 45 秒）；開新專案、接續對話連線 8 秒、讀取 60 秒；回應只取 speak（開專案、打開視窗另取 url）。
 * [transport]（GET）與 [post]（POST）可換成假的（單元測試用），預設用 HttpURLConnection。
 */
class SessionBridgeClient(
    private val baseUrl: () -> String,
    private val transport: (url: String, timeoutMs: Int) -> HttpResult = ::httpGet,
    /** 只會收到「查詢種類／HTTP 狀態／耗時」這類不含內容的文字，可以接 HLog */
    private val onLog: ((String) -> Unit)? = null,
    private val post: (url: String, jsonBody: String, timeoutMs: Int) -> HttpResult = ::httpPost,
) {
    class HttpResult(val code: Int, val body: String)

    /**
     * 「專案規劃」請電腦 A 開新專案的結果。
     * [speech] 要唸的話；[url] 成功時的 Claude 對話網址（沒有＝null）；
     * [reachable] 連得到電腦 A 並拿到 2xx 或 403＝true，連線失敗、逾時、其他 HTTP 狀態＝false（要退回派工收件匣）。
     */
    data class OpenResult(
        val speech: String,
        val url: String?,
        val reachable: Boolean,
        val ok: Boolean = false,
        val error: String? = null,
    )

    /** 專案規劃拿到 [OpenResult] 後要怎麼做（純邏輯，單元測試用） */
    enum class OpenRoute {
        /** 唸 speak，並打開 Claude 對話網址 */
        OPEN_URL,
        /** 只唸電腦端的 speak（例如 CLI 登出、太多專案）；不改送收件匣，因為收件匣一樣會失敗 */
        SPEAK,
        /** 連不到電腦 A：退回原本流程，送派工收件匣（決定 D5） */
        FALLBACK_INBOX,
    }

    /**
     * [speech] 要唸的話；[awaitingPick] 伺服器回 error=ambiguous，正在反問「第一個還是第二個」；
     * [awaitingConfirm] 伺服器回 awaiting_confirm=true，正在唸回要傳的話等倬說「確定」（接續對話）。
     * [ok] 伺服器的 ok（切換成功才接著送訊息）；[url] 只有 ok 時才帶（/sessions/open 的 Claude 對話網址）。
     */
    data class Answer(
        val speech: String,
        val awaitingPick: Boolean = false,
        val awaitingConfirm: Boolean = false,
        val ok: Boolean = false,
        val url: String? = null,
        /** switch／status／latest 成功時電腦端附上的對話最近內容（v0.41.0，已在電腦端遮罩）；沒有＝null */
        val context: SessionContext? = null,
    )

    suspend fun ask(q: SessionBridgeTrigger.Query): String = request(q.path, q.kind.name, timeoutFor(q.kind)).speech

    /** 跟 [ask] 一樣，但會告訴你是不是在等倬選第幾個；[timeoutMs] 不給就依種類（選第幾個接著問電腦時要等比較久） */
    suspend fun askForAnswer(q: SessionBridgeTrigger.Query, timeoutMs: Int = timeoutFor(q.kind)): Answer = request(q.path, q.kind.name, timeoutMs)

    /**
     * 問電腦（第二層，v0.41.0）：POST /sessions/ask {"q": 對象（空白＝目前對話）, "question": 問題}。
     * 電腦上的 Claude 讀對話紀錄＋專案檔案（只讀）回答，最多跑 120 秒，所以讀取逾時 [ASK_TIMEOUT_MS]（連線仍 8 秒）。
     * 只讀、不會傳訊息給那個對話，可以重問。問題與回答可能含專案內容：紀錄只寫 HTTP 狀態與耗時。
     */
    suspend fun askQuestion(question: String, target: String = ""): Answer =
        postAnswer("/sessions/ask", askBody(target, question), "ASK", target, ASK_TIMEOUT_MS)

    /**
     * 切換目前對話：POST /sessions/switch {"q": 對象, "follow": "status" | ""}。
     * follow=status 時電腦端可能要用 Claude 摘要（最久約 25 秒），讀取逾時 45 秒。可能回 ambiguous（反問第幾個）。
     */
    suspend fun switchTo(target: String, followStatus: Boolean): Answer =
        postAnswer("/sessions/switch", switchBody(target, followStatus), "SWITCH", null, STATUS_TIMEOUT_MS)

    /** 打開對話視窗：GET /sessions/open?q=（空白＝目前對話）；ok 時 [Answer.url] 是 Claude 對話網址 */
    suspend fun openSession(target: String): Answer =
        request(SessionBridgeTrigger.Query(SessionBridgeTrigger.Kind.OPEN, target.ifEmpty { null }).path, "OPEN_SESSION", TIMEOUT_MS)

    /** 暱稱：POST /voice-list/alias {"q", "alias", "action": "add" | "remove"}（q 空白＝目前對話） */
    suspend fun alias(c: SessionBridgeTrigger.Command.Alias): Answer =
        postAnswer("/voice-list/alias", aliasBody(c), "ALIAS", null, TIMEOUT_MS)

    /** 打開對話視窗時先打一下：叫醒電腦 A 的連線、請它先摘要新回應（5 秒逾時，不唸、不管結果） */
    suspend fun warm() {
        if (baseUrl().isBlank()) return
        request("/warm", "WARM", 5_000)
    }

    /** 設定頁「測試連線」用：GET /health */
    suspend fun health(): String = request("/health", "HEALTH").speech

    /**
     * 專案規劃：POST /projects/open {"idea": 想法原文}。電腦 A 要建資料夾、啟動 Claude，最多約 40 秒才回，逾時設 45 秒。
     * 想法原文與回應都可能含個人或公務內容：紀錄只寫 HTTP 狀態與耗時。
     */
    suspend fun openProject(idea: String): OpenResult = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        try {
            val r = post(baseUrl().trim().trimEnd('/') + "/projects/open", openBody(idea), OPEN_TIMEOUT_MS)
            onLog?.invoke("OPEN HTTP ${r.code} ${System.currentTimeMillis() - start}ms")
            openResultFor(r.code, r.body)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            onLog?.invoke("OPEN 連線失敗 ${e.javaClass.simpleName} ${System.currentTimeMillis() - start}ms")
            // 請求已經送到電腦 A、只是等太久：電腦可能還在開，退回收件匣會變成同一個想法開兩個專案
            if (e is SentNoReply) OpenResult(OPEN_PENDING_SPEECH, null, reachable = true, error = "no_reply")
            else OpenResult(speechForError(e), null, reachable = false)
        }
    }

    /**
     * 接續對話：POST /sessions/message {"q": 對象, "text": 內容}。電腦端先找對話、唸回要傳的話（awaiting_confirm），
     * 倬說「確定」才用 [confirmMessage] 真的送出。內容可能含公務資料：紀錄只寫 HTTP 狀態與耗時。
     */
    suspend fun sendMessage(m: SessionBridgeTrigger.Message): Answer =
        postAnswer("/sessions/message", messageBody(m), "MESSAGE", m.target)

    /**
     * 接續對話的確認：POST /sessions/message/confirm（body "{}"）。電腦要先結束舊程序再啟動，可能要十幾秒，讀取逾時 60 秒。
     * 已送出但等不到回應 → 不重送，請倬稍後用「〈對象〉最新回應」查（[target] 只用來組這句話，不送出）。
     */
    suspend fun confirmMessage(target: String?): Answer =
        postAnswer("/sessions/message/confirm", "{}", "CONFIRM", target)

    private suspend fun postAnswer(
        path: String,
        body: String,
        label: String,
        target: String?,
        timeoutMs: Int = MESSAGE_TIMEOUT_MS,
    ): Answer = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        try {
            val r = post(baseUrl().trim().trimEnd('/') + path, body, timeoutMs)
            onLog?.invoke("$label HTTP ${r.code} ${System.currentTimeMillis() - start}ms")
            messageAnswerFor(r.code, r.body)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            onLog?.invoke("$label 連線失敗 ${e.javaClass.simpleName} ${System.currentTimeMillis() - start}ms")
            // 請求已送到電腦 A、只是等太久：電腦可能已經在處理，不能讓倬重講一次（會送兩次）
            Answer(
                when {
                    e !is SentNoReply -> speechForError(e)
                    label == "ASK" -> ASK_NO_REPLY_SPEECH
                    label == "MESSAGE" || label == "CONFIRM" -> noReplySpeech(target)
                    else -> SENT_NO_REPLY_SPEECH
                },
            )
        }
    }

    private suspend fun request(path: String, label: String, timeoutMs: Int = TIMEOUT_MS): Answer = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        try {
            val r = transport(baseUrl().trim().trimEnd('/') + path, timeoutMs)
            onLog?.invoke("$label HTTP ${r.code} ${System.currentTimeMillis() - start}ms")
            // 新端點（status／open）非 2xx 時電腦端會用 speak 說明原因
            if (label == "STATUS" || label == "OPEN_SESSION") messageAnswerFor(r.code, r.body) else answerFor(r.code, r.body)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            onLog?.invoke("$label 連線失敗 ${e.javaClass.simpleName} ${System.currentTimeMillis() - start}ms")
            Answer(speechForError(e))
        }
    }

    /**
     * 原樣的 HTTP 回應（對話跳轉畫面要清單與錯誤碼，不只要 speak）。
     * 連線失敗時 [error] 有值、[code] 是 0、[body] 是 null。內容可能含對話標題：只記 HTTP 狀態與耗時。
     */
    class Raw(val code: Int, val body: String?, val error: Throwable? = null)

    /** GET [path]，不解讀內容；[label] 只用在紀錄 */
    suspend fun getRaw(path: String, label: String, timeoutMs: Int = TIMEOUT_MS): Raw = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        try {
            val r = transport(baseUrl().trim().trimEnd('/') + path, timeoutMs)
            onLog?.invoke("$label HTTP ${r.code} ${System.currentTimeMillis() - start}ms")
            Raw(r.code, r.body)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            onLog?.invoke("$label 連線失敗 ${e.javaClass.simpleName} ${System.currentTimeMillis() - start}ms")
            Raw(0, null, e)
        }
    }

    /** 跟 [getRaw] 一樣，但是 POST；已送到卻等不到回應時 [Raw.error] 是 [SentNoReply] */
    suspend fun postRaw(path: String, jsonBody: String, label: String, timeoutMs: Int = TIMEOUT_MS): Raw = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        try {
            val r = post(baseUrl().trim().trimEnd('/') + path, jsonBody, timeoutMs)
            onLog?.invoke("$label HTTP ${r.code} ${System.currentTimeMillis() - start}ms")
            Raw(r.code, r.body)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            onLog?.invoke("$label 沒有回應 ${e.javaClass.simpleName} ${System.currentTimeMillis() - start}ms")
            Raw(0, null, e)
        }
    }

    /** POST 已經送到電腦 A，等回應時逾時（跟連不上不同：電腦可能已經在處理） */
    class SentNoReply(cause: Throwable) : java.io.IOException("sent, no reply", cause)

    companion object {
        const val TIMEOUT_MS = 8_000
        /** 開新專案：電腦端暖機後約 10 秒、剛重開時可能 40 秒以上才回應（連線本身仍是 [TIMEOUT_MS]） */
        const val OPEN_TIMEOUT_MS = 60_000
        /** 已送出但等不到回應：不退回收件匣（避免開兩個），請倬稍後用語音查 */
        const val OPEN_PENDING_SPEECH = "電腦 A 收到了，但還沒回覆。可能還在開，等一下說「語音清單有哪些」看看有沒有新專案。"
        const val OPEN_DONE_SPEECH = "已開好新專案。"
        /** 接續對話：送訊息、確認都等 60 秒（確認時電腦要先結束舊程序再啟動）；連線本身仍是 [TIMEOUT_MS] */
        const val MESSAGE_TIMEOUT_MS = 60_000
        /** 等確認時倬說「不要」：不打電腦 */
        const val MESSAGE_CANCEL_SPEECH = "好，沒有送出。"
        /** 狀況查詢、切換：電腦端可能要用 Claude 摘要（最久約 25 秒），讀取逾時 45 秒（連線仍是 [TIMEOUT_MS]） */
        const val STATUS_TIMEOUT_MS = 45_000
        /** 問電腦：電腦端最多跑 120 秒，手機等 150 秒（連線仍是 [TIMEOUT_MS]） */
        const val ASK_TIMEOUT_MS = 150_000
        /** 問電腦時先唸的過場 */
        const val ASK_WAIT_SPEECH = "我去查一下，大概一分鐘。"
        /** 問電腦已送出但 150 秒還沒回答（開頭是「電腦 A 收到了」，算連線結果句） */
        const val ASK_NO_REPLY_SPEECH = "電腦 A 收到了，但查太久還沒回答，等一下說「再問一次」。"
        /** 切換、暱稱已送出但等不到回應 */
        const val SENT_NO_REPLY_SPEECH = "電腦 A 收到了，但還沒回覆，等一下再問問看。"

        /** 各種 GET 查詢的讀取逾時：狀況 45 秒，其他 8 秒 */
        fun timeoutFor(kind: SessionBridgeTrigger.Kind): Int =
            if (kind == SessionBridgeTrigger.Kind.STATUS) STATUS_TIMEOUT_MS else TIMEOUT_MS

        /** 接續對話已送出、等不到回應時唸的話；[target] 空字串＝目前對話（改請倬問「目前狀況」） */
        fun noReplySpeech(target: String?): String =
            if (target == "") "電腦 A 收到了，但還沒回覆。等一下說「目前狀況」看看有沒有送出。"
            else "電腦 A 收到了，但還沒回覆。等一下說「${target ?: "專案名稱"}最新回應」看看有沒有送出。"
        /** 連線結果這類固定句子（不含對話內容）：可以照實記進給 AI 的對話紀錄 */
        fun isTransportSpeech(text: String): Boolean =
            text.startsWith("電腦 A 收到了") || text.startsWith("電腦 A 沒有回應") || text.startsWith("語音總機")

        /** 連不到電腦 A、改送派工收件匣時先唸這句，再接收件匣的結果 */
        const val OPEN_FALLBACK_SPEECH = "電腦 A 沒有回應，已改送派工收件匣，電腦開機後會處理。"
        const val OFFLINE_SPEECH = "電腦 A 沒有回應，可能關機或睡眠中。"
        const val FORBIDDEN_SPEECH = "語音總機拒絕連線，請確認手機的 Tailscale 帳號。"
        const val EMPTY_SPEECH = "語音總機沒有回覆內容。"
        const val BAD_URL_SPEECH = "語音總機的網址設定有誤，請到設定檢查。"
        /** TTS 一次唸太長會很久；伺服器本來就只回 1～3 句，這裡只是保險 */
        const val MAX_SPEECH = 400

        /** HTTP 回應 → 要唸的話（純邏輯，單元測試用） */
        fun speechFor(code: Int, body: String): String {
            if (code == 403) return FORBIDDEN_SPEECH
            if (code !in 200..299) return "語音總機回應異常（HTTP $code）。"
            val json = runCatching { JSONObject(body) }.getOrNull() ?: return "語音總機的回應看不懂。"
            val speak = json.optString("speak", "").let { if (json.isNull("speak")) "" else it }
                .replace(Regex("\\s+"), " ").trim()
            if (speak.isEmpty()) return EMPTY_SPEECH
            return if (speak.length > MAX_SPEECH) speak.take(MAX_SPEECH) + "……" else speak
        }

        /** HTTP 回應 → 要唸的話＋是不是在反問第幾個（純邏輯，單元測試用） */
        fun answerFor(code: Int, body: String): Answer {
            val speech = speechFor(code, body)
            if (code !in 200..299) return Answer(speech)
            val json = runCatching { JSONObject(body) }.getOrNull() ?: return Answer(speech)
            // bad_pick：說了不存在的號碼，電腦端還記著候選，手機也繼續等「第幾個」
            val ambiguous = json.optString("error", "") in setOf("ambiguous", "bad_pick") && speech != EMPTY_SPEECH
            // 接續對話：電腦端唸回要傳的話、等「確定」（pick 的回應也可能帶）；同時反問第幾個時先選
            val confirm = !ambiguous && json.optBoolean("awaiting_confirm", false) && speech != EMPTY_SPEECH
            val ok = json.optBoolean("ok", false)
            val url = json.optString("url", "").takeIf { ok && !json.isNull("url") && it.isNotBlank() }?.trim()
            return Answer(speech, awaitingPick = ambiguous, awaitingConfirm = confirm, ok = ok, url = url, context = SessionContext.parse(json.optJSONObject("context")))
        }

        /** 接續對話的回應：跟 [answerFor] 一樣，但非 2xx 時 body 有 speak 就唸 speak（電腦端會說明為什麼不能送） */
        fun messageAnswerFor(code: Int, body: String): Answer {
            if (code !in 200..299) {
                val json = runCatching { JSONObject(body) }.getOrNull()
                if (json != null && !json.isNull("speak")) {
                    val speak = json.optString("speak", "").replace(Regex("\\s+"), " ").trim()
                    if (speak.isNotEmpty()) return Answer(if (speak.length > MAX_SPEECH) speak.take(MAX_SPEECH) + "……" else speak)
                }
            }
            return answerFor(code, body)
        }

        /** POST /sessions/message 的 body（用 JSONObject 編，中文與引號都安全） */
        fun messageBody(m: SessionBridgeTrigger.Message): String = JSONObject().put("q", m.target).put("text", m.text).toString()

        /** POST /sessions/switch 的 body：follow 只有 "status" 或空字串 */
        fun switchBody(target: String, followStatus: Boolean): String =
            JSONObject().put("q", target).put("follow", if (followStatus) "status" else "").toString()

        /** POST /sessions/ask 的 body：q 空白＝目前對話 */
        fun askBody(target: String, question: String): String =
            JSONObject().put("q", target).put("question", question).toString()

        /** POST /voice-list/alias 的 body */
        fun aliasBody(c: SessionBridgeTrigger.Command.Alias): String =
            JSONObject().put("q", c.target).put("alias", c.alias).put("action", if (c.remove) "remove" else "add").toString()

        /** POST /projects/open 的 body（用 JSONObject 編，中文與引號都安全） */
        fun openBody(idea: String): String = JSONObject().put("idea", idea).toString()

        /** POST /projects/open 的 HTTP 回應 → [OpenResult]（純邏輯，單元測試用） */
        fun openResultFor(code: Int, body: String): OpenResult {
            if (code == 403) return OpenResult(FORBIDDEN_SPEECH, null, reachable = true, error = "forbidden")
            // 404（電腦端還沒有這個 API）：電腦 A 沒處理，退回收件匣。
            // 5xx：電腦端可能做到一半（資料夾已建）才出錯，不退回收件匣，免得開兩個
            if (code == 404) return OpenResult("語音總機回應異常（HTTP $code）。", null, reachable = false, error = "http_$code")
            if (code !in 200..299) return OpenResult("語音總機開專案時出錯（HTTP $code），請在電腦上確認。", null, reachable = true, error = "http_$code")
            val json = runCatching { JSONObject(body) }.getOrNull()
                ?: return OpenResult("語音總機的回應看不懂。", null, reachable = true, error = "bad_response")
            val ok = json.optBoolean("ok", false)
            val url = json.optString("url", "").takeIf { !json.isNull("url") && it.isNotBlank() }?.trim()
            val error = json.optString("error", "").takeIf { !json.isNull("error") && it.isNotBlank() }
            var speech = speechFor(code, body)
            if (speech == EMPTY_SPEECH && ok) speech = OPEN_DONE_SPEECH
            return OpenResult(speech, if (ok) url else null, reachable = true, ok = ok, error = error)
        }

        /** 專案規劃的路由：成功有網址就打開；連得到但失敗只唸；連不到才退回收件匣 */
        fun routeFor(r: OpenResult): OpenRoute = when {
            !r.reachable -> OpenRoute.FALLBACK_INBOX
            r.ok && r.url != null -> OpenRoute.OPEN_URL
            else -> OpenRoute.SPEAK
        }

        /** 連線例外 → 要唸的話：連不上、逾時、找不到主機一律當電腦 A 沒回應 */
        fun speechForError(e: Throwable): String = when (e) {
            is java.net.MalformedURLException -> BAD_URL_SPEECH
            is IllegalArgumentException -> BAD_URL_SPEECH
            else -> OFFLINE_SPEECH
        }

        private fun httpGet(url: String, timeoutMs: Int): HttpResult {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = minOf(timeoutMs, TIMEOUT_MS)   // 連不上很快就知道；讀取可以等比較久（狀況 45 秒）
                readTimeout = timeoutMs
                useCaches = false
                setRequestProperty("Accept", "application/json")
            }
            try {
                val code = conn.responseCode
                val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                return HttpResult(code, text)
            } finally {
                conn.disconnect()
            }
        }

        private fun httpPost(url: String, jsonBody: String, timeoutMs: Int): HttpResult {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = TIMEOUT_MS      // 連不上很快就知道（電腦關機），才能退回收件匣
                readTimeout = timeoutMs
                useCaches = false
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
            }
            try {
                conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
                val code = try {
                    conn.responseCode
                } catch (e: java.net.SocketTimeoutException) {
                    throw SentNoReply(e)          // 請求已送出，等回應逾時
                }
                val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                return HttpResult(code, text)
            } finally {
                conn.disconnect()
            }
        }
    }
}

/**
 * 語音總機反問「你是說第一個還是第二個？」後的待選狀態：2 分鐘內說「第一個」才打 /sessions/pick。
 * 電腦端也只記住候選 2 分鐘，兩邊一致。[clock] 可注入（單元測試用）。
 */
class SessionBridgePick(private val clock: () -> Long = System::currentTimeMillis) {
    private var until = 0L

    val active: Boolean get() = until > 0 && clock() < until

    /** 伺服器回 ambiguous 時呼叫 */
    fun arm() {
        until = clock() + WINDOW_MS
    }

    fun clear() {
        until = 0L
    }

    /**
     * 每一句話都先問這裡：待選期間說「第一個」→ 回 PICK 查詢；不管有沒有命中，待選都清掉
     * （說了別的話＝放棄選擇，照常處理）。沒有待選或已過期一律回 null。
     */
    fun take(utterance: String): SessionBridgeTrigger.Query? {
        val wasActive = active
        clear()
        if (!wasActive) return null
        val n = SessionBridgeTrigger.pick(utterance) ?: return null
        return SessionBridgeTrigger.Query(SessionBridgeTrigger.Kind.PICK, n = n)
    }

    companion object {
        const val WINDOW_MS = 120_000L
    }
}

/**
 * 接續對話的等確認狀態：電腦端唸回「要跟〈對象〉說〈內容〉，確定嗎？」後 2 分鐘內，
 * 下一句是肯定 → 送 /sessions/message/confirm；短句否定 → 不打電腦；其他話 → 放棄確認、照常處理。
 * [clock] 可注入（單元測試用）。
 */
class SessionBridgeConfirm(private val clock: () -> Long = System::currentTimeMillis) {
    private var until = 0L
    private var target: String? = null

    /** [confirmed] 說了肯定（要送）或否定（不送）；[target] 是要接續的對象（組「〈對象〉最新回應」提示用，可能是 null） */
    data class Decision(val confirmed: Boolean, val target: String?)

    val active: Boolean get() = until > 0 && clock() < until

    /** 伺服器回 awaiting_confirm=true 時呼叫 */
    fun arm(target: String?) {
        this.target = target
        until = clock() + WINDOW_MS
    }

    fun clear() {
        until = 0L
        target = null
    }

    /** 每一句話都先問這裡；不管有沒有命中，等確認都清掉。沒在等、過期或講了別的話回 null（照常處理） */
    fun take(utterance: String): Decision? {
        val wasActive = active
        val t = target
        clear()
        if (!wasActive) return null
        // 「不要，改成跑 lint」這種長句是新指令，不是回答；只有短句才算否定（跟行事曆確認一樣）
        if (OfflineParser.isNegative(utterance) && OfflineParser.normalize(utterance).length <= 6) return Decision(false, t)
        if (OfflineParser.isAffirmative(utterance)) return Decision(true, t)
        return null
    }

    companion object {
        const val WINDOW_MS = 120_000L
    }
}

/**
 * 電腦端附在 switch／status／latest 回應裡的對話最近內容（session-bridge v0.6.0，倬 2026-12-15 決定）。
 * [text] 是最近幾輪（最多約 6000 字），電腦端已遮罩身分證、手機、Email、金鑰；[at] 是電腦端的時間（毫秒）。
 * 用途：倬追問這個對話時交給 AI（MiniMax 國際版）回答（第一層）。倬說明他的專案沒有公務個資（AI-PROFILE §4 例外）。
 */
data class SessionContext(
    val id: String,
    val title: String,
    val aliases: List<String> = emptyList(),
    val project: String = "",
    val status: String = "",
    val text: String,
    val at: Long = 0L,
) {
    companion object {
        /** 交給 AI 的內容上限（電腦端約 6000 字，這裡只是保險） */
        const val MAX_TEXT = 8000

        /** 解析 context 欄位（純函式）；沒有、不是物件或 text 空白回 null */
        fun parse(o: JSONObject?): SessionContext? {
            if (o == null) return null
            fun str(k: String) = if (o.isNull(k)) "" else o.optString(k, "").trim()
            val text = str("text")
            if (text.isEmpty()) return null
            val aliases = o.optJSONArray("aliases")?.let { a ->
                (0 until a.length()).mapNotNull { i -> if (a.isNull(i)) null else a.optString(i).trim().takeIf { it.isNotEmpty() } }
            }.orEmpty()
            return SessionContext(
                id = str("id"),
                title = str("title"),
                aliases = aliases,
                project = str("project"),
                status = str("status"),
                text = if (text.length > MAX_TEXT) text.takeLast(MAX_TEXT) else text,
                at = o.optLong("at", 0L),
            )
        }
    }
}

/**
 * 記住最近一次電腦端給的對話內容，有效 [VALID_MS]（30 分鐘，從手機收到時算）。
 * 切換到別的對話就換新（[replace] 傳 null＝切換成功但那個對話沒附內容，舊的也不能再用）。[clock] 可注入（單元測試用）。
 */
class SessionContextMemory(private val clock: () -> Long = System::currentTimeMillis) {
    private var ctx: SessionContext? = null
    private var at = 0L

    /** 有效的內容；過期或沒有回 null */
    val current: SessionContext?
        get() = ctx?.takeIf { clock() - at <= VALID_MS }

    /** 30 分鐘內切換過（或拿到過內容）：「問它」「幫我查」才成立 */
    val hasCurrent: Boolean
        get() = at > 0 && clock() - at <= VALID_MS

    fun replace(c: SessionContext?) {
        ctx = c
        at = clock()
    }

    fun clear() {
        ctx = null
        at = 0L
    }

    companion object {
        const val VALID_MS = 30 * 60 * 1000L
    }
}

/**
 * 問電腦（第二層）的固定句型，不經 AI（v0.41.0）：
 * - 「問它〈問題〉」「幫我問它〈問題〉」「問一下它〈問題〉」→ 目前對話（[hasCurrent] 才成立）
 * - 「幫我查〈問題〉」→ 目前對話（[hasCurrent] 才成立，天氣、行程這類手機上的查詢不搶）
 * - 「問一下鍵盤〈問題〉」「問鍵盤那個對話〈問題〉」→ 〈名稱〉必須是目前對話的標題或暱稱（[knownNames]），
 *   或明講「對話／視窗／專案」；只靠停頓切開的（「問一下老婆，晚餐吃什麼」）不算。
 */
object SessionBridgeAsk {
    /** [target] 空字串＝目前對話；[question] 保留原話（去掉開頭停頓） */
    data class Ask(val target: String, val question: String)

    private const val P = "\\s，。、！？!?,.；;：:～~…\\-"
    private val lead = Regex("^[$P]+")
    private val polite = Regex("^(?:請你|請|麻煩你|麻煩|嘿|欸|喂)?(?:幫我|替我)?")
    /** 「問它」「問問它」「問一下它」「去問它」 */
    private val askIt = Regex("^(?:去)?(?:問一下|問問|問)(?:它|這個對話)(?:一下)?(?:說|看看|看)?(.*)$", RegexOption.DOT_MATCHES_ALL)
    /** 「幫我查」：polite 已經吃掉「幫我」，所以這裡看原句開頭 */
    private val lookUp = Regex("^(?:請你|請|麻煩你|麻煩)?(?:幫我|替我)(?:查一下|查查|查)(.*)$", RegexOption.DOT_MATCHES_ALL)
    /** 「問一下〈名稱〉…」「問〈名稱〉…」 */
    private val askNamed = Regex("^(?:去)?(?:問一下|問問|問)(.+)$", RegexOption.DOT_MATCHES_ALL)
    /** 名稱後面明講的「那個對話／對話／視窗／專案」 */
    private val namedMarker = Regex("^(.+?)(?:那一?個)?(?:的)?(?:對話視窗|對話|視窗|專案)(?:裡|裡面)?(?:的)?(.*)$", RegexOption.DOT_MATCHES_ALL)
    /** 「幫我查」後面是手機上的查詢（天氣、行程、交通、股價…）就不搶 */
    private val phoneTopic = Regex(
        "天氣|氣溫|下雨|颱風|空氣|行程|行事曆|鬧鐘|計時|電量|電池|交通|路況|塞車|公車|捷運|火車|高鐵|航班|班機|" +
            "股票|股價|股市|匯率|新聞|地址|電話|附近|餐廳|怎麼去|營業|翻譯|單字|英文|意思|派工|工單|待辦|包裹|訂單|外送|比賽|音量|網路",
    )
    private const val MIN_QUESTION = 2

    /**
     * 是問電腦的固定句型就回 [Ask]，不是回 null。純函式。
     * [hasCurrent] 有有效的目前對話（30 分鐘內切換或問過狀況）；[knownNames] 目前對話的標題與暱稱。
     */
    fun parse(utterance: String, hasCurrent: Boolean, knownNames: List<String> = emptyList()): Ask? {
        val raw = utterance.trim().replace(lead, "")
        if (raw.isEmpty() || DispatchTrigger.parse(raw) != null) return null
        if (hasCurrent) {
            lookUp.matchEntire(raw)?.let { m ->
                val q = question(m.groupValues[1]) ?: return null
                if (phoneTopic.containsMatchIn(q)) return null
                return Ask("", q)
            }
        }
        val t = raw.replace(polite, "").replace(lead, "")
        askIt.matchEntire(t)?.let { m ->
            if (!hasCurrent) return null
            return question(m.groupValues[1])?.let { Ask("", it) }
        }
        val m = askNamed.matchEntire(t) ?: return null
        val body = m.groupValues[1].replace(lead, "")
        // 名稱是目前對話的標題或暱稱：直接切（不用停頓）；最長的先比
        if (hasCurrent) {
            val nb = SessionBridgeTrigger.normalize(body)
            knownNames.map { it.trim() }.filter { it.length >= 2 }.sortedByDescending { it.length }.forEach { name ->
                val nn = SessionBridgeTrigger.normalize(name)
                if (nn.isNotEmpty() && nb.startsWith(nn)) {
                    val rest = cutAfter(body, nn) ?: return@forEach
                    val rest2 = rest.replace(Regex("^(?:那一?個)?(?:的)?(?:對話視窗|對話|視窗|專案)?(?:裡|裡面)?(?:的)?"), "")
                    return question(rest2)?.let { Ask("", it) }
                }
            }
        }
        // 明講「對話／視窗／專案」的名稱
        val mk = namedMarker.matchEntire(body) ?: return null
        val name = mk.groupValues[1].replace(Regex("[$P]"), "")
        if (name.isEmpty() || name.length > 15) return null
        val target = SessionBridgeTrigger.keyword(SessionBridgeTrigger.normalize(name), strict = true) ?: return null
        if (target in setOf("它", "他", "她", "這個", "那個")) return null
        val q = question(mk.groupValues[2]) ?: return null
        return Ask(target, q)
    }

    /** 原句 [body] 去掉開頭正規化後等於 [nn] 的那一段（中間可能夾空白或標點），回剩下的部分 */
    private fun cutAfter(body: String, nn: String): String? {
        var i = 0
        var matched = 0
        while (i < body.length && matched < nn.length) {
            val c = body[i]
            if (SessionBridgeTrigger.normalize(c.toString()).isEmpty()) { i++; continue }
            if (c.lowercaseChar() != nn[matched]) return null
            matched++
            i++
        }
        return if (matched == nn.length) body.substring(i) else null
    }

    private fun question(raw: String): String? {
        val q = raw.replace(lead, "").trim()
        if (SessionBridgeTrigger.normalize(q).length < MIN_QUESTION || q.length > SessionBridgeTrigger.MAX_MESSAGE) return null
        return q
    }
}
