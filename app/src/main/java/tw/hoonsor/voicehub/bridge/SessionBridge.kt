package tw.hoonsor.voicehub.bridge

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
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

    enum class Kind { SEARCH, LATEST, STATS, TOP }

    /** [keyword] 只有 SEARCH／LATEST 有；[includeArchived] 是句子裡有「包含封存」 */
    data class Query(val kind: Kind, val keyword: String? = null, val includeArchived: Boolean = false) {
        /** 要打的路徑（含查詢字串） */
        val path: String
            get() {
                val params = mutableListOf<String>()
                keyword?.let { params += "q=" + enc(it) }
                // /sessions/top 的契約沒有 include_archived，不送
                if (includeArchived && kind != Kind.TOP) params += "include_archived=true"
                val base = when (kind) {
                    Kind.SEARCH -> "/sessions"
                    Kind.LATEST -> "/sessions/latest"
                    Kind.STATS -> "/stats"
                    Kind.TOP -> "/sessions/top"
                }
                return if (params.isEmpty()) base else base + "?" + params.joinToString("&")
            }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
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
 * 語音總機的 HTTP 用戶端。逾時 8 秒；所有回應只取 speak。
 * [transport] 可換成假的（單元測試用），預設用 HttpURLConnection。
 */
class SessionBridgeClient(
    private val baseUrl: () -> String,
    private val transport: (url: String, timeoutMs: Int) -> HttpResult = ::httpGet,
    /** 只會收到「查詢種類／HTTP 狀態／耗時」這類不含內容的文字，可以接 HLog */
    private val onLog: ((String) -> Unit)? = null,
) {
    class HttpResult(val code: Int, val body: String)

    suspend fun ask(q: SessionBridgeTrigger.Query): String = request(q.path, q.kind.name)

    /** 設定頁「測試連線」用：GET /health */
    suspend fun health(): String = request("/health", "HEALTH")

    private suspend fun request(path: String, label: String): String = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val speech = try {
            val r = transport(baseUrl().trim().trimEnd('/') + path, TIMEOUT_MS)
            onLog?.invoke("$label HTTP ${r.code} ${System.currentTimeMillis() - start}ms")
            speechFor(r.code, r.body)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            onLog?.invoke("$label 連線失敗 ${e.javaClass.simpleName} ${System.currentTimeMillis() - start}ms")
            speechForError(e)
        }
        speech
    }

    companion object {
        const val TIMEOUT_MS = 8_000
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
    }
}
