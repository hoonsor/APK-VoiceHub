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
     * LIST_SHOW／LIST_ADD／LIST_REMOVE：語音清單（查看、加入、移除）。
     * PICK：回答「你是說第一個還是第二個？」，只有 [SessionBridgePick] 在待選期間才會判斷（[pick]），[parse] 不會回 PICK。
     */
    enum class Kind { SEARCH, LATEST, STATS, TOP, LIST_SHOW, LIST_ADD, LIST_REMOVE, PICK }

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

    /** 要傳給電腦 A 某個對話的一句話：[target] 對象（已清成關鍵字），[text] 內容（保留原話的標點） */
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
    private val msgPersonExact = setOf("他", "她", "它", "他們", "她們", "它們", "大家")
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
        val target = keyword(n.replace(msgThat, ""), strict = true) ?: return null
        val text = rawText.replace(msgLead, "").trim()
        if (normalize(text).isEmpty() || text.length > MAX_MESSAGE) return null
        return Message(target, text)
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
 * 語音總機的 HTTP 用戶端。查詢逾時 8 秒；開新專案、接續對話連線 8 秒、讀取 60 秒；所有回應只取 speak（開專案另取 url）。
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
     */
    data class Answer(val speech: String, val awaitingPick: Boolean = false, val awaitingConfirm: Boolean = false)

    suspend fun ask(q: SessionBridgeTrigger.Query): String = request(q.path, q.kind.name).speech

    /** 跟 [ask] 一樣，但會告訴你是不是在等倬選第幾個 */
    suspend fun askForAnswer(q: SessionBridgeTrigger.Query): Answer = request(q.path, q.kind.name)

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

    private suspend fun postAnswer(path: String, body: String, label: String, target: String?): Answer = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        try {
            val r = post(baseUrl().trim().trimEnd('/') + path, body, MESSAGE_TIMEOUT_MS)
            onLog?.invoke("$label HTTP ${r.code} ${System.currentTimeMillis() - start}ms")
            messageAnswerFor(r.code, r.body)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            onLog?.invoke("$label 連線失敗 ${e.javaClass.simpleName} ${System.currentTimeMillis() - start}ms")
            // 請求已送到電腦 A、只是等太久：電腦可能已經在處理，不能讓倬重講一次（會送兩次）
            Answer(if (e is SentNoReply) noReplySpeech(target) else speechForError(e))
        }
    }

    private suspend fun request(path: String, label: String): Answer = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        try {
            val r = transport(baseUrl().trim().trimEnd('/') + path, TIMEOUT_MS)
            onLog?.invoke("$label HTTP ${r.code} ${System.currentTimeMillis() - start}ms")
            answerFor(r.code, r.body)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            onLog?.invoke("$label 連線失敗 ${e.javaClass.simpleName} ${System.currentTimeMillis() - start}ms")
            Answer(speechForError(e))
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

        /** 接續對話已送出、等不到回應時唸的話 */
        fun noReplySpeech(target: String?): String =
            "電腦 A 收到了，但還沒回覆。等一下說「${target ?: "專案名稱"}最新回應」看看有沒有送出。"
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
            return Answer(speech, awaitingPick = ambiguous, awaitingConfirm = confirm)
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
                connectTimeout = timeoutMs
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
