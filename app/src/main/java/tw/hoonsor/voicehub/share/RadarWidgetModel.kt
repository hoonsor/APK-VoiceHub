package tw.hoonsor.voicehub.share

import org.json.JSONArray
import org.json.JSONObject
import tw.hoonsor.voicehub.bridge.JumpWidgetModel
import tw.hoonsor.voicehub.bridge.SessionBridgeClient
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * 桌面小工具「新知雷達」（F51）的純邏輯：語音總機 GET /radar/widget → 一列一則、存檔、標題列。
 * 挑哪幾則、怎麼排在電腦端決定（40 號 session-bridge 的 radar.py），這裡只負責顯示。不碰 Android（RadarWidgetModelTest）。
 */
object RadarWidgetModel {
    enum class Kind { ITEM, PODCAST, PODCAST_DONE, PODCAST_FAILED }

    /** [tag] 標題右邊的小字（來源或 Podcast 狀態）；[url] 點了要開的網頁；[source] 來源分類代號，對應 [Source.key] */
    data class Row(val id: String, val title: String, val text: String, val tag: String, val url: String, val kind: Kind, val source: String = "")

    /** 來源分類。有哪些、怎麼排由電腦端給（27 號網站的定義），手機不寫死 */
    data class Source(val key: String, val label: String)

    /** 標籤列的一格；[key] 空字串＝全部 */
    data class Tab(val key: String, val text: String, val on: Boolean)

    /** [next] 按「更多」要換到第幾頁；null＝放得下，不用「更多」 */
    data class TabBar(val tabs: List<Tab>, val next: Int? = null)

    /** [batchDate] 最新一批新知是哪天；[batchCount] 那批共幾則、[recommended] 其中推薦分數 4 以上且還沒看的 */
    data class Snapshot(
        val rows: List<Row> = emptyList(),
        val batchDate: String = "",
        val batchCount: Int = 0,
        val recommended: Int = 0,
        val fetchedAtMs: Long = 0,
        val failure: String? = null,
        val sources: List<Source> = emptyList(),
    )

    /** Podcast 都是從 YouTube 影片做的，所以跟著 YouTube 那一類 */
    private const val PODCAST_SOURCE = "youtube"
    const val ALL = "全部"
    const val MORE = "更多"

    const val SITE = "https://knowledge-radar-nine.vercel.app"

    fun onResponse(old: Snapshot, raw: SessionBridgeClient.Raw, nowMs: Long): Snapshot {
        val why = when {
            raw.error is java.net.MalformedURLException || raw.error is IllegalArgumentException -> "語音總機網址有誤"
            raw.error != null -> "連不到電腦 A"
            raw.code == 502 -> "語音總機沒在執行"
            raw.code == 404 -> "語音總機要更新"
            raw.code !in 200..299 -> "語音總機回應異常"
            else -> null
        }
        if (why != null) return old.copy(failure = why)
        return parse(old, raw.body, nowMs) ?: old.copy(failure = "語音總機回應異常")
    }

    private fun parse(old: Snapshot, body: String?, nowMs: Long): Snapshot? {
        val o = runCatching { JSONObject(body ?: "") }.getOrNull() ?: return null
        val items = o.optJSONArray("items") ?: return null
        val fresh = objects(o.optJSONArray("podcasts")).map(::podcast)
        // 電腦讀不到 Podcast 狀態、又沒有上次的可以給時，留著手機上原本的，不要讓它們憑空消失
        val pods = if (fresh.isEmpty() && !o.optBoolean("podcasts_ok", true)) old.rows.filter { it.kind != Kind.ITEM } else fresh
        val news = objects(items).map { Row(it.str("id"), it.str("title"), it.str("text"), it.str("source"), it.str("url"), Kind.ITEM, it.str("source_key").ifEmpty { it.str("source") }) }
            .filter { it.id.isNotEmpty() }
        // 語音總機 v0.10.0 以前沒有 sources：先照收到的內容湊
        val sources = objects(o.optJSONArray("sources")).map { Source(it.str("key"), it.str("label")) }.filter { it.key.isNotEmpty() && it.label.isNotEmpty() }
            .ifEmpty { news.filter { it.source.isNotEmpty() }.map { Source(it.source, it.tag) }.distinct() }
        return Snapshot(pods + news, o.str("batch_date"), o.optInt("batch_count"), o.optInt("recommended"), nowMs, sources = sources)
    }

    private fun podcast(o: JSONObject): Row {
        val note = o.str("note")
        val (tag, text, kind) = when (o.str("state")) {
            "done" -> Triple("可以聽了", "點一下打開 SoundFlow", Kind.PODCAST_DONE)
            "failed" -> Triple("Podcast 失敗", note.ifEmpty { "再分享一次就會重做" }, Kind.PODCAST_FAILED)
            // 排隊或製作中但有錯誤說明：例如 NotebookLM 登入過期，要倬處理才會繼續
            "processing" -> Triple("Podcast 製作中", note.ifEmpty { "做好會出現在 SoundFlow" }, if (note.isEmpty()) Kind.PODCAST else Kind.PODCAST_FAILED)
            else -> Triple("Podcast 排隊中", note.ifEmpty { "做好會出現在 SoundFlow" }, if (note.isEmpty()) Kind.PODCAST else Kind.PODCAST_FAILED)
        }
        return Row("pod:" + o.str("id"), o.str("title"), text, tag, o.str("url"), kind, PODCAST_SOURCE)
    }

    private fun objects(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    private fun JSONObject.str(key: String): String = if (isNull(key)) "" else optString(key, "").trim()

    // ---- 顯示 ----

    fun header(s: Snapshot, nowMs: Long, zone: ZoneId, widthDp: Int, refreshing: Boolean = false): OutcomeWidgetModel.Header {
        val time = if (s.fetchedAtMs > 0) JumpWidgetModel.clock(s.fetchedAtMs, nowMs, zone) else ""
        val compact = OutcomeWidgetModel.isCompact(widthDp)
        val warn = !refreshing && s.failure != null && time.isNotEmpty()
        val status = when {
            refreshing -> "更新中…"
            warn -> if (compact) "斷線 $time" else "${s.failure}・$time"
            time.isEmpty() || compact -> time
            else -> "$time 更新"
        }
        val count = if (s.batchDate.isEmpty()) "新知雷達" else "${day(s.batchDate, nowMs, zone)} ${s.batchCount} 則新知"
        val wide = widthDp <= 0 || widthDp >= 300
        return OutcomeWidgetModel.Header(count, if (s.batchDate.isEmpty() || !wide || warn) "" else "推薦 ${s.recommended}", status, warn, true)
    }

    /** 今天、昨天，再早就寫月／日：電腦幾天沒開時看得出這批是舊的 */
    fun day(date: String, nowMs: Long, zone: ZoneId): String {
        val d = runCatching { LocalDate.parse(date) }.getOrNull() ?: return "最新"
        return when (ChronoUnit.DAYS.between(d, Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate())) {
            0L -> "今天"
            1L -> "昨天"
            else -> "${d.monthValue}/${d.dayOfMonth}"
        }
    }

    // ---- 來源標籤 ----

    /** 選了某一類就只留那一類；空字串＝全部 */
    fun visible(s: Snapshot, filter: String): List<Row> = if (filter.isEmpty()) s.rows else s.rows.filter { it.source == filter }

    /**
     * 標籤列：沒有新知的類別不顯示，但正選著的那個一定留著（不然看不出現在在篩什麼）。
     * 寬度不夠時先拿掉則數，再不夠就分頁，用「更多」輪流換；每一頁都有「全部」。
     * [page] null＝顯示選中那一類所在的頁；[width] 量一格的寬度（含左右留白），由畫面端提供
     */
    fun tabBar(s: Snapshot, filter: String, page: Int?, avail: Int, width: (String) -> Int): TabBar {
        val counts = s.rows.filter { it.kind == Kind.ITEM }.groupingBy { it.source }.eachCount()
        val shown = s.sources.filter { it.key == filter || (counts[it.key] ?: 0) > 0 || s.rows.any { r -> r.source == it.key } }
        if (shown.isEmpty()) return TabBar(emptyList())
        val all = Tab("", ALL, shown.none { it.key == filter })
        fun tab(it: Source, count: Boolean) = Tab(it.key, if (count) "${it.label} ${counts[it.key] ?: 0}" else it.label, it.key == filter)
        for (count in listOf(true, false)) {
            val tabs = listOf(all) + shown.map { tab(it, count) }
            if (tabs.sumOf { width(it.text) } <= avail) return TabBar(tabs)
        }
        val room = avail - width(ALL) - width(MORE)
        val pages = mutableListOf(mutableListOf<Tab>())
        var used = 0
        for (t in shown.map { tab(it, false) }) {
            val w = width(t.text)
            if (used + w > room && pages.last().isNotEmpty()) { pages.add(mutableListOf()); used = 0 }
            pages.last().add(t)
            used += w
        }
        val at = page?.let { it % pages.size } ?: pages.indexOfFirst { p -> p.any { it.on } }.coerceAtLeast(0)
        return TabBar(listOf(all) + pages[at], if (pages.size > 1) (at + 1) % pages.size else null)
    }

    /** 矮到只剩一列時不放標籤列，也就不篩選 */
    fun tabsFit(heightDp: Int): Boolean = heightDp <= 0 || heightDp >= 150

    fun emptyText(s: Snapshot, filter: String): String? {
        if (s.rows.isEmpty() || visible(s, filter).isNotEmpty()) return emptyText(s)
        return "這一批沒有還沒看的「${s.sources.firstOrNull { it.key == filter }?.label ?: filter}」\n按「$ALL」看其他來源"
    }

    fun emptyText(s: Snapshot): String? = when {
        s.rows.isNotEmpty() -> null
        s.fetchedAtMs <= 0 && s.failure == "語音總機要更新" -> "電腦 A 的語音總機還是舊版\n重新啟動語音總機後，再按重新整理"
        s.fetchedAtMs <= 0 && s.failure != null -> "${s.failure}\n確認電腦 A 開著、手機的 Tailscale 有連線，再按重新整理"
        s.fetchedAtMs <= 0 -> "正在讀取新知…"
        else -> "這一批都看完了\n點這裡打開新知雷達"
    }

    /** 只開 https 網頁；其他一律回首頁 */
    fun safeUrl(url: String?): String = url?.takeIf { it.startsWith("https://") } ?: SITE

    // ---- 存檔 ----

    fun encode(s: Snapshot): String = JSONObject()
        .put("date", s.batchDate).put("count", s.batchCount).put("rec", s.recommended).put("at", s.fetchedAtMs)
        .apply { if (s.failure != null) put("failure", s.failure) }
        .put("rows", JSONArray().apply {
            s.rows.forEach {
                put(JSONObject().put("id", it.id).put("title", it.title).put("text", it.text).put("tag", it.tag).put("url", it.url).put("kind", it.kind.name).put("src", it.source))
            }
        })
        .put("sources", JSONArray().apply { s.sources.forEach { put(JSONObject().put("key", it.key).put("label", it.label)) } }).toString()

    /** 看不懂就當成沒存過 */
    fun decode(raw: String?): Snapshot = runCatching {
        val o = JSONObject(raw ?: "")
        Snapshot(
            objects(o.getJSONArray("rows")).map { Row(it.getString("id"), it.getString("title"), it.getString("text"), it.getString("tag"), it.getString("url"), Kind.valueOf(it.getString("kind")), it.str("src")) },
            o.getString("date"), o.getInt("count"), o.getInt("rec"), o.getLong("at"), o.str("failure").ifEmpty { null },
            objects(o.optJSONArray("sources")).map { Source(it.getString("key"), it.getString("label")) },
        )
    }.getOrDefault(Snapshot())
}
