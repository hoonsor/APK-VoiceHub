package tw.hoonsor.voicehub.bridge

import org.json.JSONObject
import java.text.Normalizer

/**
 * 對話跳轉（F47）的純邏輯：把語音總機 `GET /voice-list` 的清單解析、篩選、排序，
 * 以及把 `GET /sessions/open`（與 `/sessions/pick`）的回應判斷成「開這個網址／再選第幾個／開不了＋原因」。
 * 不碰 Android、不連線（單元測試 SessionJumpTest）。畫面在 ui/JumpActivity.kt。
 *
 * 資料只來自電腦 A 的語音總機（契約：40-利姆路／session-bridge／contract.json），手機不另存一份。
 * 對話標題可能含公務內容：只顯示在畫面上，不寫進 Log、不送雲端 AI。
 */
object SessionJump {
    const val SOURCE_CLAUDE = "claude"

    /** 語音清單的一筆（欄位名稱照 bridge.py 的 item()）；不認得的欄位忽略、缺的欄位用預設值 */
    data class Item(
        val id: String,
        val title: String,
        val project: String = "",
        /** busy／waiting／idle／closed；沒看過的值照樣顯示 */
        val status: String = "",
        val kind: String = "",
        /** 最後活動時間（epoch 秒）；沒有＝0 */
        val lastActivity: Long = 0,
        val starred: Boolean = false,
        val aliases: List<String> = emptyList(),
        /** 對話來源；語音總機目前沒有這個欄位，沒給就是 Claude（之後可能有 Antigravity） */
        val source: String = SOURCE_CLAUDE,
        /**
         * 手機現在開不開得了（有沒有 Remote Control 代號）。語音總機 v0.8.0 起清單每筆都有；
         * null＝舊版語音總機沒給這個欄位，這時不知道，退回用 [closed] 猜。
         */
        val remote: Boolean? = null,
    ) {
        /** 電腦上的程式沒在跑：手機一定開不了（Remote Control 代號是跑著的程式才有） */
        val closed: Boolean get() = status == "closed"

        /**
         * 事先就知道手機開不了。清單有 [remote] 就照它（跟 /sessions/open 回不回 no_remote 是同一個判斷）；
         * 沒有就只知道「程式沒在跑」的一定開不了，其他要點了才知道。
         * 清單是讀到當下的狀態，點的時候仍以 /sessions/open 的回應為準。
         */
        val unreachable: Boolean get() = remote?.not() ?: closed

        /** 問 /sessions/open 時用的關鍵字：暱稱完全相符在電腦端最優先，沒有暱稱才用標題 */
        val openQuery: String get() = aliases.firstOrNull { it.isNotBlank() } ?: title
    }

    /** 這一筆是怎麼符合的；順序就是排序的優先順序 */
    enum class Match { ALIAS_EXACT, ALIAS_PREFIX, ALIAS, TITLE, PROJECT }

    /** [match] 是 null＝沒有輸入關鍵字（全部列出） */
    data class Row(val item: Item, val match: Match?)

    /** 連線或回應的問題種類（畫面用它決定要不要給「重試」「到設定」） */
    enum class Failure { OFFLINE, FORBIDDEN, BAD_SETTING, HTTP, BAD_RESPONSE, NO_REMOTE, AMBIGUOUS, NOT_FOUND, WRONG_SESSION, BAD_LINK }

    /** 給倬看的說明：[title] 一句話講發生什麼事，[detail] 講怎麼處理 */
    data class Notice(val failure: Failure, val title: String, val detail: String)

    sealed interface ListResult {
        /** [starredOutside]：桌面版釘選、但不在語音清單裡的對話數（這些不會出現在清單） */
        data class Ok(val items: List<Item>, val starredOutside: Int) : ListResult
        data class Failed(val notice: Notice) : ListResult
    }

    sealed interface OpenResult {
        /** 可以開：[url] 已確認是 https://claude.ai/code/… */
        data class Url(val url: String) : OpenResult
        /** 電腦端反問第幾個，而且候選裡有我們要的那一筆：接著打 /sessions/pick?n= */
        data class Pick(val n: Int) : OpenResult
        data class Refused(val notice: Notice) : OpenResult
    }

    // ---- 比對 ----

    /** 跟電腦端暱稱規則一樣的正規化：NFKC（全形轉半形）＋小寫＋去掉所有空白 */
    fun norm(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase().replace(Regex("[\\s\\u3000]+"), "")

    private fun matchOf(item: Item, q: String): Match? {
        val aliases = item.aliases.map(::norm).filter { it.isNotEmpty() }
        return when {
            aliases.any { it == q } -> Match.ALIAS_EXACT
            aliases.any { it.startsWith(q) } -> Match.ALIAS_PREFIX
            aliases.any { it.contains(q) } -> Match.ALIAS
            norm(item.title).contains(q) -> Match.TITLE
            norm(item.project).contains(q) -> Match.PROJECT
            else -> null
        }
    }

    /**
     * 依輸入篩選並排序。排序跟電腦版（117 號 F-04）一致：暱稱完全相符 > 暱稱開頭 > 暱稱包含 > 標題 > 專案；
     * 同一級裡釘選的在前，再依最近活動。[query] 空白＝全部（釘選在前、最近活動在前）。
     */
    fun filter(items: List<Item>, query: String): List<Row> {
        val q = norm(query)
        val rows = if (q.isEmpty()) items.map { Row(it, null) } else items.mapNotNull { i -> matchOf(i, q)?.let { Row(i, it) } }
        return rows.sortedWith(
            compareBy<Row> { it.match?.ordinal ?: 0 }
                .thenByDescending { it.item.starred }
                .thenByDescending { it.item.lastActivity }
                .thenBy { it.item.title },
        )
    }

    // ---- 顯示用文字 ----

    fun statusLabel(status: String): String = when (status) {
        "busy" -> "工作中"
        "waiting" -> "等你核准"
        "idle" -> "閒置"
        "closed" -> "電腦上沒在跑"
        "" -> ""
        else -> status
    }

    /** 「剛剛」「5 分鐘前」「3 小時前」「2 天前」；沒有時間回空字串 */
    fun ago(nowSec: Long, thenSec: Long): String {
        if (thenSec <= 0) return ""
        val d = (nowSec - thenSec).coerceAtLeast(0)
        return when {
            d < 60 -> "剛剛"
            d < 3600 -> "${d / 60} 分鐘前"
            d < 86400 -> "${d / 3600} 小時前"
            else -> "${d / 86400} 天前"
        }
    }

    /**
     * 清單上方那一行。清單有 remote 欄位：「12 個對話，其中 4 個手機開不了」；
     * 舊版語音總機沒有：只數得出電腦上沒在跑的。
     */
    fun summary(items: List<Item>): String {
        if (items.any { it.remote != null }) {
            val n = items.count { it.unreachable }
            return if (n == 0) "${items.size} 個對話" else "${items.size} 個對話，其中 $n 個手機開不了（沒開 Remote Control 或沒在跑）"
        }
        val closed = items.count { it.closed }
        return if (closed == 0) "${items.size} 個對話" else "${items.size} 個對話，其中 $closed 個電腦上沒在跑（手機開不了）"
    }

    // ---- 回應解析 ----

    private val OFFLINE = Notice(Failure.OFFLINE, "連不到電腦 A", "請確認電腦 A 開著而且沒有睡眠，手機的 Tailscale 也已經連線，再按「重試」。")
    private val FORBIDDEN = Notice(Failure.FORBIDDEN, "語音總機拒絕連線", "手機的 Tailscale 要登入跟電腦 A 同一個帳號。")
    private val BAD_SETTING = Notice(Failure.BAD_SETTING, "語音總機的網址設定有誤", "到「設定」把語音總機網址改正（預設值可以直接用）。")
    private val BAD_RESPONSE = Notice(Failure.BAD_RESPONSE, "語音總機的回應看不懂", "電腦上的語音總機可能版本不合，請在電腦上確認。")

    /** 連線例外或非 2xx → 說明；正常（2xx）回 null */
    private fun transportNotice(raw: SessionBridgeClient.Raw): Notice? {
        raw.error?.let { e ->
            return if (e is java.net.MalformedURLException || e is IllegalArgumentException) BAD_SETTING else OFFLINE
        }
        if (raw.code == 403) return FORBIDDEN
        if (raw.code !in 200..299) return Notice(Failure.HTTP, "語音總機回應異常（HTTP ${raw.code}）", "稍後再試；一直這樣的話請在電腦上看語音總機的紀錄。")
        return null
    }

    /** GET /voice-list 的回應 → 清單 */
    fun parseList(raw: SessionBridgeClient.Raw): ListResult {
        transportNotice(raw)?.let { return ListResult.Failed(it) }
        val json = runCatching { JSONObject(raw.body ?: "") }.getOrNull() ?: return ListResult.Failed(BAD_RESPONSE)
        val arr = json.optJSONArray("items") ?: return ListResult.Failed(BAD_RESPONSE)
        val items = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = str(o, "id")
            val title = str(o, "title")
            if (id.isEmpty() || title.isEmpty()) return@mapNotNull null
            val al = o.optJSONArray("aliases")
            Item(
                id = id,
                title = title,
                project = str(o, "project"),
                status = str(o, "status"),
                kind = str(o, "kind"),
                lastActivity = o.optLong("last_activity", 0),
                starred = o.optBoolean("starred", false),
                aliases = if (al == null) emptyList() else (0 until al.length()).map { al.optString(it, "").trim() }.filter { it.isNotEmpty() },
                source = str(o, "source").lowercase().ifEmpty { SOURCE_CLAUDE },
                remote = o.opt("remote") as? Boolean,   // 不是布林（或沒有）就當成不知道
            )
        }
        return ListResult.Ok(items, json.optInt("starred", 0))
    }

    /**
     * GET /sessions/open 或 /sessions/pick 的回應 → 要怎麼做。[expectedId] 是倬點的那一筆的 id：
     * 電腦端是用名稱比對的，回來的 id 不一樣就不開（寧可不開，也不要開錯對話）。
     * [allowPick]：第一次問可以接著選第幾個；選完還是反問就放棄。
     */
    fun parseOpen(raw: SessionBridgeClient.Raw, expectedId: String, allowPick: Boolean = true): OpenResult {
        transportNotice(raw)?.let { return OpenResult.Refused(it) }
        val json = runCatching { JSONObject(raw.body ?: "") }.getOrNull() ?: return OpenResult.Refused(BAD_RESPONSE)
        if (json.optBoolean("ok", false)) {
            val id = str(json, "id")
            if (id.isNotEmpty() && id != expectedId) return OpenResult.Refused(WRONG_SESSION)
            val url = str(json, "url")
            return if (isSessionUrl(url)) OpenResult.Url(url)
            else OpenResult.Refused(Notice(Failure.BAD_LINK, "電腦回的網址不是 Claude 對話", "沒有打開。請在電腦上確認語音總機的版本。"))
        }
        return when (str(json, "error")) {
            "no_remote" -> OpenResult.Refused(NO_REMOTE)
            "ambiguous", "bad_pick" -> {
                val c = json.optJSONArray("candidates")
                val n = if (c == null || !allowPick) null else (0 until c.length()).firstNotNullOfOrNull { i ->
                    c.optJSONObject(i)?.takeIf { str(it, "id") == expectedId }?.optInt("n", 0)?.takeIf { it in 1..5 }
                }
                if (n != null) OpenResult.Pick(n) else OpenResult.Refused(AMBIGUOUS)
            }
            "not_found", "no_last", "no_pending" -> OpenResult.Refused(
                Notice(Failure.NOT_FOUND, "電腦上找不到這個對話", "清單可能過期了，按右上角重新整理再試。"),
            )
            else -> OpenResult.Refused(BAD_RESPONSE)
        }
    }

    private val NO_REMOTE = Notice(
        Failure.NO_REMOTE,
        "手機開不了這個對話",
        "它在電腦上沒有開 Remote Control，或程式沒在跑。要在電腦上看；在電腦上讓它重新跑起來並開著 Remote Control 之後，這裡才開得了。",
    )
    private val AMBIGUOUS = Notice(
        Failure.AMBIGUOUS,
        "電腦上有好幾個名稱很像的對話，分不出是哪一個",
        "沒有打開。替這個對話取一個暱稱（對語音總控說「把某某的暱稱設成某某」，或在電腦上設定），之後就不會分不清。",
    )
    private val WRONG_SESSION = Notice(
        Failure.WRONG_SESSION,
        "電腦找到的是另一個名稱很像的對話",
        "沒有打開。替你要的對話取一個暱稱，之後就能直接對到。",
    )

    /** 只接受 https://claude.ai/code/<代號>（電腦端回什麼就開什麼太危險） */
    fun isSessionUrl(url: String): Boolean {
        val u = runCatching { java.net.URI(url.trim()) }.getOrNull() ?: return false
        return u.scheme == "https" && u.host == "claude.ai" && (u.path ?: "").startsWith("/code/") && u.path.length > "/code/".length
    }

    /** /sessions/open 的路徑（q 用暱稱或標題） */
    fun openPath(item: Item): String =
        SessionBridgeTrigger.Query(SessionBridgeTrigger.Kind.OPEN, item.openQuery).path

    fun pickPath(n: Int): String = SessionBridgeTrigger.Query(SessionBridgeTrigger.Kind.PICK, n = n).path

    private fun str(o: JSONObject, key: String): String = if (o.isNull(key)) "" else o.optString(key, "").trim()
}
