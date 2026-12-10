package tw.hoonsor.voicehub.voice

import org.json.JSONArray
import org.json.JSONObject

/**
 * 音量鍵快捷動作（倬 2026-12-10）：某個按法 → 直接執行某個 APP 的 Agent 動作，不叫出對話畫面。
 * 第一個用途：「加、加、減、減」→ 靈感筆記的快速訪談錄音（tw.hoonsor.ideanote:interview_quick_toggle）。
 * 存在設定 "volumeBindings"（JSON 陣列），跟著設定一起備份。純邏輯，JVM 測試見 VolumeBindingsTest。
 */
data class VolumeBinding(
    val id: String,
    /** VolumePattern 名稱 */
    val pattern: String,
    /** 目標 APP 套件名（語音總控自己的動作用自己的套件名） */
    val target: String,
    val action: String,
    val params: JSONObject = JSONObject(),
    val enabled: Boolean = true,
    /** 顯示用：APP 名稱與動作標題（目錄讀不到時也看得懂綁了什麼） */
    val appLabel: String = "",
    val actionTitle: String = "",
) {
    /** 記錄與通知用的名稱，例如「靈感筆記 快速訪談錄音」 */
    val displayName: String get() = "${appLabel.ifBlank { target }} ${actionTitle.ifBlank { action }}"

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("pattern", pattern)
        .put("target", target)
        .put("action", action)
        .put("params", params)
        .put("enabled", enabled)
        .put("appLabel", appLabel)
        .put("actionTitle", actionTitle)

    companion object {
        fun fromJson(j: JSONObject) = VolumeBinding(
            id = j.optString("id").ifBlank { java.util.UUID.randomUUID().toString() },
            pattern = j.optString("pattern"),
            target = j.optString("target"),
            action = j.optString("action"),
            params = j.optJSONObject("params") ?: JSONObject(),
            enabled = j.optBoolean("enabled", true),
            appLabel = j.optString("appLabel"),
            actionTitle = j.optString("actionTitle"),
        )
    }
}

object VolumeBindings {
    /** 靈感筆記的快速訪談錄音：新增畫面找得到它就預設選它 */
    const val IDEANOTE_PKG = "tw.hoonsor.ideanote"
    const val IDEANOTE_QUICK = "interview_quick_toggle"
    val DEFAULT_PATTERN = VolumePattern.UP2_DOWN2

    fun parse(json: String): List<VolumeBinding> = runCatching {
        val a = JSONArray(json.ifBlank { "[]" })
        (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(VolumeBinding::fromJson) }
            .filter { it.target.isNotBlank() && it.action.isNotBlank() && VolumePattern.orNull(it.pattern) != null }
    }.getOrDefault(emptyList())

    fun serialize(list: List<VolumeBinding>): String = JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()

    /**
     * 這個按法能不能用；不能用回傳原因（設定頁顯示）。
     * assistantPattern：「叫出語音總控」目前的按法（關著時傳 null 就不檢查）。exceptId：正在編輯的那一組。
     * 停用的組也算佔用：之後打開時才不會撞在一起。
     */
    fun conflict(pattern: String, assistantPattern: String?, list: List<VolumeBinding>, exceptId: String?): String? {
        val p = VolumePattern.orNull(pattern) ?: return "請選按法"
        if (assistantPattern != null && p.name == assistantPattern) return "「${p.label}」已經用來叫出語音總控"
        list.firstOrNull { it.id != exceptId && it.pattern == p.name }?.let { return "「${p.label}」已經綁給「${it.displayName}」" }
        return null
    }

    /** 換「叫出語音總控」的按法時檢查：跟哪一組快捷動作撞到（沒撞回 null） */
    fun takenBy(pattern: String, list: List<VolumeBinding>): VolumeBinding? = list.firstOrNull { it.pattern == pattern }

    /** 新增時預設的按法：加加減減沒人用就選它，否則選第一個沒人用的 */
    fun defaultPattern(assistantPattern: String?, list: List<VolumeBinding>): VolumePattern? =
        (listOf(DEFAULT_PATTERN) + VolumePattern.entries).firstOrNull { conflict(it.name, assistantPattern, list, null) == null }

    /** 新增時預設的動作：目錄裡有靈感筆記的快速訪談錄音就選它（正式版優先，其次 LAB 版） */
    fun defaultTarget(packagesWithQuickToggle: List<String>): String? =
        packagesWithQuickToggle.firstOrNull { it == IDEANOTE_PKG }
            ?: packagesWithQuickToggle.firstOrNull { it.startsWith("$IDEANOTE_PKG.") }
}

/**
 * 多組音量鍵偵測的分派（純邏輯）：「叫出語音總控」與每一組快捷動作各有一個偵測器，
 * 每一下都餵給全部偵測器；任一組比對成功就清空全部，避免同一串按鍵觸發兩件事。
 * 同一下有兩組同時成功（設定重複，例如還原了舊備份）時取清單裡排前面的（叫出語音總控排第一）。
 */
class VolumeGestureDispatcher<K>(entries: List<Pair<K, VolumePattern>>, gapMs: Long, totalMs: Long) {
    constructor(entries: List<Pair<K, VolumePattern>>, speed: VolumeSpeed) : this(entries, speed.gapMs, speed.totalMs)

    data class Match<K>(val key: K, val pattern: VolumePattern, val original: Int)

    private val detectors: List<Pair<K, VolumeGestureDetector>> =
        entries.map { (k, p) -> k to VolumeGestureDetector(p, gapMs, totalMs) }

    val isEmpty: Boolean get() = detectors.isEmpty()

    /** 按鍵事件（音量還沒變）用 */
    fun feed(before: Int, after: Int, at: Long): Match<K>? = pick { it.feed(before, after, at) }

    /** 系統音量廣播用（會補回被合併掉的那一下，見 [VolumeGestureDetector.feedObserved]） */
    fun feedObserved(before: Int, after: Int, at: Long): Match<K>? = pick { it.feedObserved(before, after, at) }

    fun sync(volume: Int) = detectors.forEach { it.second.sync(volume) }

    fun reset() = detectors.forEach { it.second.reset() }

    private inline fun pick(feedOne: (VolumeGestureDetector) -> Int?): Match<K>? {
        var hit: Match<K>? = null
        // 每一個都要餵到（不能找到就停），各偵測器的「上次看到的音量」才會一致
        detectors.forEach { (k, d) ->
            val original = feedOne(d)
            if (original != null && hit == null) hit = Match(k, d.pattern, original)
        }
        if (hit != null) reset()
        return hit
    }
}
