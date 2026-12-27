package tw.hoonsor.voicehub.bridge

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId

/**
 * 桌面小工具「暱稱按鈕」（F48）的純邏輯：從語音清單挑出要放成按鈕的對話、排順序、
 * 把上次的清單存成文字（連不到電腦 A 時照樣顯示）、決定標題列要寫什麼。
 * 不碰 Android、不連線（單元測試 JumpWidgetModelTest）。畫面在 widget/。
 *
 * 小工具只存暱稱、對話 id、最後活動時間，不存對話標題（標題可能含公務內容）。
 */
object JumpWidgetModel {
    /** 一顆按鈕：字就是暱稱 */
    data class Button(
        val id: String, val alias: String, val lastActivity: Long = 0, val starred: Boolean = false,
        /** 對話來源（目前只有 Claude）；小工具用它決定畫哪個圖示 */
        val source: String = SessionJump.SOURCE_CLAUDE,
    )

    /**
     * 小工具記住的東西。
     * [fetchedAtMs]：[buttons] 是什麼時候從電腦 A 讀到的（0＝從來沒讀到過）。
     * [failure]：最近一次更新失敗的原因（[SessionJump.Failure] 的名稱）；最近一次成功＝null。
     * [blocked]：點了才發現手機開不了的對話，id → 當時的最後活動時間與記下的時間。
     */
    data class Snapshot(
        val buttons: List<Button> = emptyList(),
        val fetchedAtMs: Long = 0,
        val failure: String? = null,
        val blocked: Map<String, Block> = emptyMap(),
    )

    data class Block(val lastActivity: Long, val atMs: Long)

    /** 「手機開不了」的記號最多留這麼久；之後重新列出來讓倬再試（可能已經在電腦上開了 Remote Control） */
    const val BLOCK_TTL_MS = 24 * 60 * 60 * 1000L

    // ---- 挑按鈕 ----

    /**
     * 語音清單 → 按鈕。條件：有暱稱、手機開得了。
     * 清單有 remote 欄位（語音總機 v0.8.0 起）就照它，「手機開不了」的記號不用看（電腦說的比較新）。
     * 沒有這個欄位（舊版語音總機）：只知道 `closed` 的一定開不了，程式在跑但沒開 Remote Control 的會先列出來，
     * 點了才知道，再靠記號拿掉（見 [block]）。
     *
     * 順序固定，不跟著最近活動跳：釘選的在前，再照暱稱排。按鈕位置會記在手上，不能每次更新就換位置。
     */
    fun pick(items: List<SessionJump.Item>, blocked: Map<String, Block> = emptyMap(), nowMs: Long = 0): List<Button> =
        items.asSequence()
            .filter { !it.unreachable }
            .filter { it.remote != null || !isBlocked(blocked[it.id], it.lastActivity, nowMs) }
            .mapNotNull { i -> i.aliases.firstOrNull { it.isNotBlank() }?.let { Button(i.id, it.trim(), i.lastActivity, i.starred, i.source) } }
            .distinctBy { it.id }
            .sortedWith(compareByDescending<Button> { it.starred }.thenBy { SessionJump.norm(it.alias) }.thenBy { it.id })
            .toList()

    /** 記號還算不算數：對話之後有新的活動（可能重新跑起來了）或放太久就不算 */
    private fun isBlocked(b: Block?, lastActivity: Long, nowMs: Long): Boolean =
        b != null && b.lastActivity == lastActivity && (nowMs <= 0 || nowMs - b.atMs < BLOCK_TTL_MS)

    // ---- 區塊：同一種來源的按鈕放在一起 ----

    /** 一個區塊＝一種來源的全部按鈕（按鈕順序照 [pick]） */
    data class Section(val source: String, val buttons: List<Button>)

    /** Claude 排第一，其他來源照名稱；目前只會有 Claude 一個區塊 */
    fun sections(buttons: List<Button>): List<Section> =
        buttons.groupBy { it.source }.map { Section(it.key, it.value) }
            .sortedWith(compareBy<Section> { it.source != SessionJump.SOURCE_CLAUDE }.thenBy { it.source })

    /** 區塊標題列上的名稱 */
    fun sourceName(source: String): String = when (source) {
        SessionJump.SOURCE_CLAUDE -> "Claude"
        else -> source.replaceFirstChar { it.uppercase() }
    }

    /** 清單的一列：區塊標題，或一排按鈕 */
    sealed interface Line {
        data class Title(val source: String) : Line
        data class Buttons(val buttons: List<Button>) : Line
    }

    /**
     * 依欄數排成一列一列。第一個區塊的標題不在這裡（它在小工具最上面那一行，不跟著捲），
     * 第二個區塊起各有一列標題。
     */
    fun lines(buttons: List<Button>, columns: Int): List<Line> {
        val n = columns.coerceAtLeast(1)
        return sections(buttons).flatMapIndexed { i, sec ->
            (if (i == 0) emptyList() else listOf(Line.Title(sec.source))) + sec.buttons.chunked(n).map { Line.Buttons(it) }
        }
    }

    /** 小工具寬度（dp）→ 欄數：左右邊距共 10dp，一欄至少 82dp（76dp 的按鈕＋6dp 間距） */
    fun columns(widthDp: Int): Int = if (widthDp <= 0) 4 else ((widthDp - 10) / 82).coerceIn(1, 8)

    // ---- 狀態變化 ----

    /** 從電腦 A 讀到新清單 */
    fun onList(old: Snapshot, items: List<SessionJump.Item>, nowMs: Long): Snapshot {
        // 清單裡已經沒有的對話、記號已經不算數的、清單自己就說得出開不開得了的，順手清掉
        val byId = items.associateBy { it.id }
        val keep = old.blocked.filter { (id, b) -> byId[id]?.let { it.remote == null && isBlocked(b, it.lastActivity, nowMs) } == true }
        return Snapshot(pick(items, keep, nowMs), nowMs, null, keep)
    }

    /** 更新失敗：按鈕留著，只記原因 */
    fun onFailure(old: Snapshot, failure: SessionJump.Failure): Snapshot = old.copy(failure = failure.name)

    /** 點了才發現手機開不了：把那顆按鈕拿掉並記下來 */
    fun block(old: Snapshot, id: String, nowMs: Long): Snapshot {
        val b = old.buttons.firstOrNull { it.id == id }
        return old.copy(
            buttons = old.buttons.filter { it.id != id },
            blocked = old.blocked + (id to Block(b?.lastActivity ?: 0, nowMs)),
        )
    }

    /** 倬自己按重新整理：把「手機開不了」的記號全部清掉，重新列出來 */
    fun clearBlocks(old: Snapshot): Snapshot = old.copy(blocked = emptyMap())

    // ---- 顯示用文字 ----

    /** 標題列。[warn]＝用琥珀色（提醒這不是最新的） */
    data class Header(val text: String, val warn: Boolean)

    fun header(s: Snapshot, nowMs: Long, zone: ZoneId, refreshing: Boolean = false, compact: Boolean = false): Header {
        if (refreshing) return Header("更新中…", false)
        val time = if (s.fetchedAtMs > 0) clock(s.fetchedAtMs, nowMs, zone) else null
        val why = s.failure?.let(::failureLabel)
        // 窄的小工具（兩欄以下）那一行還要放來源圖示與名稱，只留最短的寫法；出問題一樣是琥珀色
        if (compact) return when {
            why != null && time != null -> Header("斷線 $time", true)
            why != null -> Header("斷線", true)
            time != null -> Header(time, false)
            else -> Header("", false)
        }
        return when {
            why != null && time != null -> Header("$why · $time 的清單", true)
            why != null -> Header(why, true)
            time != null -> Header("$time 更新", false)
            else -> Header("還沒讀到清單", false)
        }
    }

    /** 沒有按鈕可放時，中間那段話；有按鈕回 null */
    fun emptyText(s: Snapshot): String? = when {
        s.buttons.isNotEmpty() -> null
        s.fetchedAtMs <= 0 && s.failure != null -> "${failureLabel(s.failure)}\n按右上角重試"
        s.fetchedAtMs <= 0 -> "正在讀取電腦 A 的語音清單…"
        else -> "沒有手機開得了的暱稱\n在電腦上替對話取暱稱並開著 Remote Control"
    }

    fun failureLabel(name: String): String = when (name) {
        SessionJump.Failure.OFFLINE.name -> "連不到電腦 A"
        SessionJump.Failure.FORBIDDEN.name -> "語音總機拒絕連線"
        SessionJump.Failure.BAD_SETTING.name -> "語音總機網址有誤"
        else -> "語音總機回應異常"
    }

    /** 今天＝「08:12」；不是今天＝「12/26 08:12」 */
    fun clock(ms: Long, nowMs: Long, zone: ZoneId): String {
        val t = Instant.ofEpochMilli(ms).atZone(zone)
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        val hm = "%02d:%02d".format(t.hour, t.minute)
        return if (t.toLocalDate() == now.toLocalDate()) hm else "${t.monthValue}/${t.dayOfMonth} $hm"
    }

    // ---- 存檔 ----

    fun encode(s: Snapshot): String = JSONObject().apply {
        put("v", 1)
        put("fetchedAt", s.fetchedAtMs)
        if (s.failure != null) put("failure", s.failure)
        put("buttons", JSONArray().apply {
            s.buttons.forEach { b ->
                put(JSONObject().put("id", b.id).put("alias", b.alias).put("la", b.lastActivity).put("star", b.starred).put("src", b.source))
            }
        })
        put("blocked", JSONObject().apply {
            s.blocked.forEach { (id, b) -> put(id, JSONObject().put("la", b.lastActivity).put("at", b.atMs)) }
        })
    }.toString()

    /** 看不懂就當成沒存過（不丟例外） */
    fun decode(raw: String?): Snapshot {
        val o = runCatching { JSONObject(raw ?: "") }.getOrNull() ?: return Snapshot()
        val arr = o.optJSONArray("buttons")
        val buttons = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { i ->
            val b = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = b.optString("id", "")
            val alias = b.optString("alias", "")
            if (id.isEmpty() || alias.isEmpty()) null else Button(id, alias, b.optLong("la", 0), b.optBoolean("star", false), b.optString("src", "").ifEmpty { SessionJump.SOURCE_CLAUDE })
        }
        val bl = o.optJSONObject("blocked")
        val blocked = if (bl == null) emptyMap() else bl.keys().asSequence().mapNotNull { id ->
            bl.optJSONObject(id)?.let { id to Block(it.optLong("la", 0), it.optLong("at", 0)) }
        }.toMap()
        return Snapshot(buttons, o.optLong("fetchedAt", 0), if (o.isNull("failure")) null else o.optString("failure", "").ifEmpty { null }, blocked)
    }
}
