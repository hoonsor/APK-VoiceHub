package tw.hoonsor.voicehub.share

import org.json.JSONArray
import org.json.JSONObject
import tw.hoonsor.voicehub.bridge.JumpWidgetModel
import tw.hoonsor.voicehub.bridge.SessionBridgeClient
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * 桌面小工具「分享成果」（F49）的純邏輯：把 101 號喜好收件匣 GET /api/outcomes 整理成一列一件分享、
 * 存成文字（連不到電腦 A 時照上次的顯示）、決定標題列要寫什麼。不碰 Android、不連線（OutcomeWidgetModelTest）。
 *
 * 狀態的判斷規則跟成果網頁一致（101 號 src/tasteinbox/web/outcomes.html 的 routeProg），那邊改了這裡要跟著改。
 * 手機只存短標題與狀態，不存分享的內文、網址、待決問題。
 */
object OutcomeWidgetModel {
    /** 標籤的語氣：畫面依它決定顏色。排序也用這個順序：要倬處理的在最前面 */
    enum class Tone { WAIT, FAIL, WORKING, DONE, QUIET }

    data class Chip(val text: String, val tone: Tone)
    data class Row(val id: String, val title: String, val chips: List<Chip>)

    /**
     * [waiting] 等倬決定的件數、[doneThisWeek] 這週（週一起）完成的項數：一件分享送去兩個專案就各算一項。
     * [total] 電腦上總共有幾件分享（[rows] 最多 [MAX_ROWS] 件）。
     * [fetchedAtMs] 0＝從來沒讀到過；[failure] 最近一次更新失敗的說明，成功＝null。
     */
    data class Snapshot(
        val rows: List<Row> = emptyList(),
        val waiting: Int = 0,
        val doneThisWeek: Int = 0,
        val total: Int = 0,
        val fetchedAtMs: Long = 0,
        val failure: String? = null,
    )

    /** 一次交給桌面的列數上限：太多桌面會拒收；其餘到網頁看 */
    const val MAX_ROWS = 20

    private val ROUTES = mapOf(
        "reproduce" to "做出成品", "tool-lab" to "工具試做", "workflow" to "改善流程", "video-style" to "影片風格",
        "poster" to "海報", "game-art" to "遊戲美術", "soundflow" to "音樂",
    )

    // ---- 讀取 ----

    /** 讀取結果併進 [old]：失敗時清單留著，只記原因 */
    fun onResponse(old: Snapshot, raw: SessionBridgeClient.Raw, nowMs: Long): Snapshot {
        val why = when {
            raw.error is java.net.MalformedURLException || raw.error is IllegalArgumentException -> "收件匣網址有誤"
            raw.error != null -> "連不到電腦 A"
            // 電腦開著、但收件匣服務沒在跑時，Tailscale 會回 502
            raw.code == 502 -> "收件匣沒在執行"
            raw.code !in 200..299 -> "收件匣回應異常"
            else -> null
        }
        if (why != null) return old.copy(failure = why)
        return parse(raw.body, nowMs) ?: old.copy(failure = "收件匣回應異常")
    }

    private fun parse(body: String?, nowMs: Long): Snapshot? {
        val json = runCatching { JSONObject(body ?: "") }.getOrNull() ?: return null
        val items = json.optJSONArray("items") ?: return null
        val today = date(json.optString("today")) ?: return null
        val monday = today.minusDays((today.dayOfWeek.value - 1).toLong())
        var done = 0
        val rows = (0 until items.length()).mapNotNull { i ->
            val o = items.optJSONObject(i) ?: return@mapNotNull null
            val id = o.str("id")
            if (id.isEmpty()) return@mapNotNull null
            val outcomes = o.optJSONObject("outcomes")
            outcomes?.keys()?.forEach { r ->
                val x = outcomes.optJSONObject(r)
                if (x?.str("state") == "done" && date(x.str("updated_at"))?.isBefore(monday) == false) done++
            }
            val title = o.optJSONObject("triage")?.str("short_title").orEmpty().ifEmpty { o.str("title") }.ifEmpty { "沒有標題的分享" }
            Row(id, title, chips(o, today))
        }
        return Snapshot(limit(rows), rows.sumOf { r -> r.chips.count { it.tone == Tone.WAIT } }, done, rows.size, nowMs)
    }

    /** 超過上限時，等倬決定的一定留著，其餘留最新的；順序不變（新的在上面） */
    fun limit(rows: List<Row>): List<Row> {
        if (rows.size <= MAX_ROWS) return rows
        val keep = rows.sortedByDescending { r -> r.chips.any { it.tone == Tone.WAIT } }.take(MAX_ROWS).toSet()
        return rows.filter { it in keep }
    }

    private fun chips(o: JSONObject, today: LocalDate): List<Chip> {
        val failed = o.optJSONObject("failed") ?: JSONObject()
        failed.optJSONObject("")?.let { return listOf(Chip(it.str("label").ifEmpty { "失敗" }, Tone.FAIL)) }
        val routes = o.optJSONObject("triage")?.optJSONArray("routes")
        if (routes == null || routes.length() == 0) return listOf(Chip("AI 判斷中", Tone.QUIET))
        return (0 until routes.length()).map { routes.optString(it) }.distinct().map { r ->
            val name = ROUTES[r] ?: r
            val sent = o.optJSONObject("dispatch")?.optJSONObject(r)
            val out = o.optJSONObject("outcomes")?.optJSONObject(r)
            val fail = failed.optJSONObject(r)
            when {
                fail != null -> Chip("$name・${fail.str("label").ifEmpty { "失敗" }}", Tone.FAIL)
                out != null -> when (out.str("state")) {
                    "waiting" -> Chip("$name・等你", Tone.WAIT)
                    "working" -> Chip("$name・進行中", Tone.WORKING)
                    "done" -> Chip("$name・完成", Tone.DONE)
                    "dropped" -> Chip("$name・沒採用", Tone.QUIET)
                    else -> Chip("$name・${out.str("state")}", Tone.QUIET)
                }
                sent?.optBoolean("skipped") == true -> Chip("$name・沒採用", Tone.QUIET)
                r == "tell-me" || sent?.optBoolean("shown") == true -> Chip("只給摘要", Tone.QUIET)
                sent != null && (date(sent.str("at"))?.let { ChronoUnit.DAYS.between(it, today) } ?: 0) >= 2 -> Chip("$name・還沒回報", Tone.QUIET)
                else -> Chip("$name・排隊中", Tone.QUIET)
            }
        }.sortedBy { it.tone }
    }

    private fun date(iso: String): LocalDate? = runCatching { LocalDate.parse(iso.take(10)) }.getOrNull()
    private fun JSONObject.str(key: String): String = if (isNull(key)) "" else optString(key, "").trim()

    // ---- 顯示 ----

    /** 寬度不到這個數字（約 2 格）就改成只有數字的小方塊 */
    fun isCompact(widthDp: Int): Boolean = widthDp in 1 until 200

    /** 一列放得下幾個標籤（每個約 104dp、最多 3 個）；沒回報寬度當成 4 格寬 */
    fun chipsPerRow(widthDp: Int): Int = if (widthDp <= 0) 3 else ((widthDp - 28) / 104).coerceIn(1, 3)

    /** 放不下的標籤收成「＋N」（版面固定三格，這裡回要顯示的標籤與剩幾個） */
    fun fit(chips: List<Chip>, max: Int): Pair<List<Chip>, Int> = chips.take(max) to (chips.size - max).coerceAtLeast(0)

    /**
     * [count] 最醒目的那句、[sub] 後面的小字（空字串＝不顯示）、[status] 右邊的更新時間；
     * [warn]＝status 用琥珀色（這不是最新的）、[calm]＝沒有等倬的事，count 不用珊瑚色。
     */
    data class Header(val count: String, val sub: String, val status: String, val warn: Boolean, val calm: Boolean)

    fun header(s: Snapshot, nowMs: Long, zone: ZoneId, widthDp: Int, refreshing: Boolean = false): Header {
        val time = if (s.fetchedAtMs > 0) JumpWidgetModel.clock(s.fetchedAtMs, nowMs, zone) else ""
        val wide = widthDp <= 0 || widthDp >= 300
        val warn = !refreshing && s.failure != null && time.isNotEmpty()
        val status = when {
            refreshing -> "更新中…"
            warn -> if (isCompact(widthDp)) "斷線 $time" else "${s.failure}・$time"
            time.isEmpty() || isCompact(widthDp) -> time
            else -> "$time 更新"
        }
        val count = if (time.isEmpty()) "分享成果" else if (s.waiting > 0) "等你 ${s.waiting}" else "沒有等你的事"
        // 斷線的說明比較長，讓出「這週完成」的位置
        val sub = if (time.isEmpty() || !wide || warn) "" else "這週完成 ${s.doneThisWeek} 項"
        return Header(count, sub, status, warn, s.waiting == 0)
    }

    /** 沒有東西可列時中間那段話；有就回 null */
    fun emptyText(s: Snapshot): String? = when {
        s.rows.isNotEmpty() -> null
        s.fetchedAtMs <= 0 && s.failure != null -> "${s.failure}\n確認電腦 A 開著、手機的 Tailscale 有連線，再按重新整理"
        s.fetchedAtMs <= 0 -> "正在讀取分享成果…"
        else -> "還沒有分享\n看到喜歡的內容，按分享選「語音總控」"
    }

    /** 成果網頁；有 [id] 就直接打開那一件（網頁用 # 後面的編號找） */
    fun pageUrl(base: String, id: String?): String =
        base.trim().trimEnd('/') + "/outcomes" + if (id.isNullOrEmpty()) "" else "#" + java.net.URLEncoder.encode(id, "UTF-8")

    // ---- 存檔 ----

    fun encode(s: Snapshot): String = JSONObject()
        .put("v", 1).put("waiting", s.waiting).put("done", s.doneThisWeek).put("total", s.total).put("at", s.fetchedAtMs)
        .apply { if (s.failure != null) put("failure", s.failure) }
        .put("rows", JSONArray().apply {
            s.rows.forEach { r ->
                put(JSONObject().put("id", r.id).put("title", r.title).put("chips", JSONArray().apply {
                    r.chips.forEach { put(JSONObject().put("text", it.text).put("tone", it.tone.name)) }
                }))
            }
        }).toString()

    /** 看不懂就當成沒存過（不丟例外） */
    fun decode(raw: String?): Snapshot = runCatching {
        val o = JSONObject(raw ?: "")
        val rows = o.getJSONArray("rows")
        Snapshot(
            rows = (0 until rows.length()).map { i ->
                val r = rows.getJSONObject(i)
                val c = r.getJSONArray("chips")
                Row(r.getString("id"), r.getString("title"), (0 until c.length()).map { c.getJSONObject(it) }.map { Chip(it.getString("text"), Tone.valueOf(it.getString("tone"))) })
            },
            waiting = o.getInt("waiting"), doneThisWeek = o.getInt("done"), total = o.getInt("total"), fetchedAtMs = o.getLong("at"),
            failure = o.str("failure").ifEmpty { null },
        )
    }.getOrDefault(Snapshot())
}
