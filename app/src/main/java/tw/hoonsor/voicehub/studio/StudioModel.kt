package tw.hoonsor.voicehub.studio

import org.json.JSONArray
import org.json.JSONObject
import tw.hoonsor.voicehub.bridge.JumpWidgetModel
import tw.hoonsor.voicehub.bridge.SessionBridgeClient
import java.net.URI
import java.time.ZoneId

/**
 * 工坊小工具（F53）的純邏輯：GET /api/projects → 一列一件、哪些做好了要通知、送草稿的內容與回應。不碰 Android（StudioModelTest）。
 */
object StudioModel {
    enum class State { BUSY, FAILED, DRAFT, DONE }

    /** [missing] 做好但有缺時的說明，只用在通知，不存檔；[path] 點了要開的頁面；[tracked] 正在製作或畫草稿，做好要通知（修改中的不通知） */
    data class Row(val id: String, val title: String, val text: String, val tag: String, val path: String, val state: State, val tracked: Boolean = false, val missing: String = "")
    data class Snapshot(val rows: List<Row> = emptyList(), val total: Int = 0, val busy: Int = 0, val fetchedAtMs: Long = 0, val failure: String? = null)

    /** 等著做好要通知的一件 */
    data class Watch(val id: String, val sinceMs: Long)
    data class News(val id: String, val title: String, val text: String, val path: String)
    data class Style(val id: String, val name: String, val tagline: String, val group: String = "")
    data class Update(val snapshot: Snapshot, val watches: List<Watch>, val news: List<News>)

    const val MAX_ROWS = 12
    const val OFFLINE = "連不到電腦 A"
    /** 超過這麼久還沒做完就不再盯（工坊自己 90 分鐘會停掉） */
    const val WATCH_LIMIT_MS = 4 * 3600_000L

    // ---- 讀清單 ----

    fun onProjects(studio: Studio, old: Snapshot, watches: List<Watch>, raw: SessionBridgeClient.Raw, nowMs: Long, zone: ZoneId): Update {
        val alive = watches.filter { nowMs - it.sinceMs < WATCH_LIMIT_MS }
        val why = whyFailed(raw)
        val all = if (why == null) parse(studio, raw.body, nowMs, zone) else null
        if (all == null) return Update(old.copy(failure = why ?: "工坊回應異常"), alive, emptyList())
        val byId = all.associateBy { it.id }
        val news = alive.mapNotNull { w -> byId[w.id]?.takeIf { it.state != State.BUSY }?.let { news(studio, it) } }
        val going = alive.filter { byId[it.id]?.state == State.BUSY }
        val found = all.filter { r -> r.tracked && going.none { it.id == r.id } }.map { Watch(it.id, nowMs) }
        // 正在做的排最前面，其他照工坊的順序（最近改過的在前）
        val rows = all.sortedBy { it.state != State.BUSY }.take(MAX_ROWS)
        return Update(Snapshot(rows, all.size, all.count { it.state == State.BUSY }, nowMs), going + found, news)
    }

    fun whyFailed(raw: SessionBridgeClient.Raw): String? = when {
        raw.error is java.net.MalformedURLException || raw.error is IllegalArgumentException -> "工坊網址有誤"
        raw.error != null -> OFFLINE
        raw.code == 502 -> "工坊沒在執行"
        raw.code == 403 -> "工坊不接受這個網址"
        raw.code !in 200..299 -> "工坊回應異常"
        else -> null
    }

    private fun parse(studio: Studio, body: String?, nowMs: Long, zone: ZoneId): List<Row>? {
        val a = runCatching { JSONArray(body ?: "") }.getOrNull() ?: return null
        return objects(a).filter { ID.matches(it.str("id")) }.map { row(studio, it, nowMs, zone) }
    }

    private fun row(studio: Studio, o: JSONObject, nowMs: Long, zone: ZoneId): Row {
        val id = o.str("id")
        val title = o.str("name").ifEmpty { "未命名" }
        val job = o.optJSONObject("job")
        val status = job?.str("status").orEmpty()
        val running = status == "queued" || status == "running"
        val note = job?.str("note").orEmpty().trim()
        val length = o.optDouble("duration", 0.0).let { if (it > 0) "${Math.round(it)} 秒" else "" }
        if (o.optBoolean("busy")) {
            val tag = when {
                !running -> "修改中"
                status == "queued" -> "排隊中"
                job?.str("kind") == "draft" -> "畫草稿中"
                else -> "製作中"
            }
            val at = job?.optLong("at") ?: 0
            val text = if (running && at > 0) "${JumpWidgetModel.clock(at, nowMs, zone)} 開始" + (if (note.isEmpty()) "，做好會通知你" else "・${note.take(80)}") else "做好後按重新整理就看得到"
            return Row(id, title, text, tag, "/", State.BUSY, tracked = running)
        }
        val updated = o.optLong("at").let { if (it > 0) "${JumpWidgetModel.clock(it, nowMs, zone)} 更新" else "" }
        fun line(vararg s: String) = s.filter { it.isNotEmpty() }.joinToString("・")
        return when {
            status == "failed" -> Row(id, title, note.ifEmpty { "點一下看原因" }.take(120), "沒做成", "/#mine", State.FAILED)
            o.optBoolean("draft") && o.optInt("layers") == 0 -> {
                // 做完後 note 可能還留著進度文字，只認「有 N 格沒畫出來」這種寫法
                val missing = if (MISSING.containsMatchIn(note)) note.take(120) else ""
                Row(id, title, missing.ifEmpty { line(length, updated) }, "草稿", studio.draftPage + id, State.DRAFT, missing = missing)
            }
            else -> {
                val video = o.optJSONObject("video")
                val old = if (video?.optBoolean("old") == true) "${studio.noun}檔是修改前的" else ""
                Row(id, title, line(length, old.ifEmpty { updated }), if (video != null) "做好了" else "可編輯", studio.donePage + id, State.DONE)
            }
        }
    }

    private fun news(studio: Studio, r: Row) = when (r.state) {
        State.DRAFT -> News(r.id, "「${r.title}」的草稿畫好了" + if (r.missing.isEmpty()) "" else "，但有缺", r.missing.ifEmpty { "點一下看草稿，滿意再按製作" }, r.path)
        State.FAILED -> News(r.id, "「${r.title}」沒有做成", r.text, r.path)
        else -> News(r.id, "「${r.title}」做好了", "點一下看${studio.noun}", r.path)
    }

    /** 下一次多久後再看：剛送出的草稿約一分半鐘就好，正式製作要二十分鐘以上 */
    fun nextCheckMs(watches: List<Watch>, nowMs: Long): Long? =
        watches.maxOfOrNull { it.sinceMs }?.let { if (nowMs - it < 6 * 60_000L) 60_000L else 4 * 60_000L }

    // ---- 說需求 ----

    fun parseStyles(raw: SessionBridgeClient.Raw): List<Style>? =
        if (whyFailed(raw) != null) null
        else runCatching { JSONArray(raw.body ?: "") }.getOrNull()?.let { a ->
            objects(a).map { Style(it.str("id"), it.str("name"), it.str("tagline"), it.str("group")) }.filter { it.id.isNotEmpty() && it.name.isNotEmpty() }
        }

    /** 上次選的還在就用它，不在就用第一個 */
    fun pickStyle(styles: List<Style>, last: String?): String? = (styles.find { it.id == last } ?: styles.firstOrNull())?.id

    /** 小卡上先列幾種風格；總數不超過 [ALL_STYLES] 就全部列出來 */
    const val QUICK_STYLES = 8
    private const val ALL_STYLES = 10

    /** 風格太多時只列前幾種（網站把最近用過的排前面）；選中的一定看得到 */
    fun quickStyles(styles: List<Style>, chosen: String?): List<Style> {
        if (styles.size <= ALL_STYLES) return styles
        val head = styles.take(QUICK_STYLES)
        val picked = styles.find { it.id == chosen }
        return if (picked == null || picked in head) head else listOf(picked) + head.dropLast(1)
    }

    /** 全部風格：找名稱、說明、分類，照分類排好（沒有分類的標題是空字串） */
    fun searchStyles(styles: List<Style>, query: String): Map<String, List<Style>> {
        val q = query.trim()
        return styles.filter { q.isEmpty() || it.name.contains(q, true) || it.tagline.contains(q, true) || it.group.contains(q, true) }.groupBy { it.group }
    }

    /** 記住的比例這個工坊沒有時，用它的第一種 */
    fun pickRatio(studio: Studio, last: String?): Ratio = studio.ratios.find { it.wire == last } ?: studio.ratios.first()

    /** ratio 只送給有方形的工坊；其他照原本的 vertical */
    fun draftBody(studio: Studio, style: String, prompt: String, ratio: Ratio): String =
        JSONObject().put("style", style).put("prompt", prompt.trim().take(MAX_PROMPT)).put("vertical", ratio == Ratio.PORTRAIT)
            .apply { if (Ratio.SQUARE in studio.ratios) put("ratio", ratio.wire) }.toString()

    const val MAX_PROMPT = 4000

    /** [id] 有值＝送成功；沒有就把內容留在小卡上，讓倬決定要不要再送 */
    data class Sent(val id: String?, val message: String)

    fun onSent(studio: Studio, raw: SessionBridgeClient.Raw): Sent {
        // 已經送到、只是等不到回應：不能叫倬直接重送，會做兩份
        if (raw.error is SessionBridgeClient.SentNoReply) return Sent(null, "電腦 A 收到了但沒回覆。先打開工坊看有沒有多一份草稿，沒有再送一次。")
        val o = runCatching { JSONObject(raw.body ?: "") }.getOrNull()
        val why = whyFailed(raw)
        if (why == OFFLINE) return Sent(null, "連不到電腦 A，沒有送出。確認電腦開著、手機的 Tailscale 有連線，再按一次送出。")
        if (why != null) return Sent(null, "沒有送出：" + (o?.str("error").orEmpty().ifEmpty { why }))
        val id = o?.str("project").orEmpty()
        return if (ID.matches(id)) Sent(id, "送出了。草稿${studio.draftTime}，畫好會通知你。") else Sent(null, "工坊的回應看不懂。先打開工坊看有沒有多一份草稿。")
    }

    /** 語音聽到的接在原本文字後面：講到一半停頓被切開時，再按一次麥克風繼續講 */
    fun append(old: String, heard: String): String = when {
        old.isBlank() -> heard.trim()
        old.trimEnd().last() in "，。！？、,.!?" -> old.trimEnd() + heard.trim()
        else -> old.trimEnd() + "，" + heard.trim()
    }.take(MAX_PROMPT)

    // ---- 顯示 ----

    data class Header(val sub: String, val status: String, val warn: Boolean)

    fun header(s: Snapshot, nowMs: Long, zone: ZoneId, refreshing: Boolean): Header {
        val time = if (s.fetchedAtMs > 0) JumpWidgetModel.clock(s.fetchedAtMs, nowMs, zone) else ""
        val warn = !refreshing && s.failure != null && time.isNotEmpty()
        val sub = if (time.isEmpty()) "" else if (s.busy > 0) "${s.busy} 件製作中" else "共 ${s.total} 件"
        return Header(sub, if (refreshing) "更新中…" else if (warn) "${s.failure}・$time" else time, warn)
    }

    fun emptyText(studio: Studio, s: Snapshot): String? = when {
        s.rows.isNotEmpty() -> null
        s.fetchedAtMs <= 0 && s.failure == OFFLINE -> "$OFFLINE\n確認電腦開著、手機的 Tailscale 有連線，再按重新整理"
        s.fetchedAtMs <= 0 && s.failure != null -> s.failure
        s.fetchedAtMs <= 0 -> "正在讀取…"
        else -> "還沒有${studio.noun}\n按「說需求」做第一件"
    }

    /** 只開工坊自己的頁面：[path] 不是以單一斜線開頭就回首頁 */
    fun pageUrl(base: String, path: String?): String =
        base.trim().trimEnd('/') + (path?.takeIf { it.startsWith("/") && !it.startsWith("//") } ?: "/")

    /** 工坊網址是 Tailscale 的而手機沒有開 VPN：網頁大概打不開，先提醒 */
    fun needsTailscale(base: String, vpnOn: Boolean): Boolean =
        !vpnOn && runCatching { URI(base.trim()).host.orEmpty().endsWith(".ts.net") }.getOrDefault(false)

    // ---- 存檔（看不懂就當成沒存過） ----

    fun encode(s: Snapshot): String = JSONObject().put("total", s.total).put("busy", s.busy).put("at", s.fetchedAtMs)
        .apply { if (s.failure != null) put("failure", s.failure) }
        .put("rows", array(s.rows) { JSONObject().put("id", it.id).put("title", it.title).put("text", it.text).put("tag", it.tag).put("path", it.path).put("state", it.state.name) })
        .toString()

    fun decode(raw: String?): Snapshot = runCatching {
        val o = JSONObject(raw ?: "")
        Snapshot(
            objects(o.getJSONArray("rows")).map { Row(it.getString("id"), it.getString("title"), it.getString("text"), it.getString("tag"), it.getString("path"), State.valueOf(it.getString("state"))) },
            o.getInt("total"), o.getInt("busy"), o.getLong("at"), o.str("failure").ifEmpty { null },
        )
    }.getOrDefault(Snapshot())

    fun encodeWatches(w: List<Watch>): String = array(w) { JSONObject().put("id", it.id).put("since", it.sinceMs) }.toString()
    fun decodeWatches(raw: String?): List<Watch> = runCatching { objects(JSONArray(raw ?: "")).map { Watch(it.getString("id"), it.getLong("since")) } }.getOrDefault(emptyList())
    fun encodeStyles(s: List<Style>): String = array(s) { JSONObject().put("id", it.id).put("name", it.name).put("tagline", it.tagline).put("group", it.group) }.toString()

    private val MISSING = Regex("^有 ?\\d+ .*沒")
    private val ID = Regex("[A-Za-z0-9_-]{1,64}")
    private fun <T> array(list: List<T>, f: (T) -> JSONObject) = JSONArray().apply { list.forEach { put(f(it)) } }
    private fun objects(a: JSONArray): List<JSONObject> = (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    private fun JSONObject.str(key: String): String = if (isNull(key)) "" else optString(key, "").trim()
}
