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
    /** 按法代碼：VolumePattern 名稱，或自訂的 SEQ:+-+-（見 [VolumePatterns]） */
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
    /**
     * 快捷動作不列出的動作：只擋「叫出語音總控」（那是「音量鍵叫出」的工作）。
     * 指令模式的開／關／切換可以綁（倬 2026-12-12：螢幕關著時用音量鍵開指令模式），
     * 之前沿用指令模式的排除清單把它們也藏起來了。
     */
    val EXCLUDED_ACTIONS = setOf("assistant_listen")

    /** 靈感筆記的快速訪談錄音：新增畫面找得到它就預設選它 */
    const val IDEANOTE_PKG = "tw.hoonsor.ideanote"
    const val IDEANOTE_QUICK = "interview_quick_toggle"
    val DEFAULT_PATTERN = VolumePattern.UP2_DOWN2

    fun parse(json: String): List<VolumeBinding> = runCatching {
        val a = JSONArray(json.ifBlank { "[]" })
        (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(VolumeBinding::fromJson) }
            .filter { it.target.isNotBlank() && it.action.isNotBlank() && VolumePatterns.stepsOf(it.pattern) != null }
    }.getOrDefault(emptyList())

    fun serialize(list: List<VolumeBinding>): String = JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()

    /**
     * 這個按法能不能用；不能用回傳原因（設定頁顯示）。
     * assistantPattern：「叫出語音總控」目前的按法（關著時傳 null 就不檢查）。exceptId：正在編輯的那一組。
     * 停用的組也算佔用：之後打開時才不會撞在一起。
     */
    fun conflict(pattern: String, assistantPattern: String?, list: List<VolumeBinding>, exceptId: String?): String? {
        val steps = VolumePatterns.stepsOf(pattern) ?: return if (pattern.startsWith("SEQ:")) "自訂按法要 ${VolumePatterns.MIN_STEPS}～${VolumePatterns.MAX_STEPS} 下" else "請選按法"
        val label = VolumePatterns.label(pattern)
        if (assistantPattern != null && VolumePatterns.stepsOf(assistantPattern) == steps) return "「$label」已經用來叫出語音總控"
        list.firstOrNull { it.id != exceptId && VolumePatterns.stepsOf(it.pattern) == steps }?.let { return "「$label」已經綁給「${it.displayName}」" }
        return null
    }

    /** 換「叫出語音總控」的按法時檢查：跟哪一組快捷動作撞到（沒撞回 null） */
    fun takenBy(pattern: String, list: List<VolumeBinding>): VolumeBinding? =
        VolumePatterns.stepsOf(pattern)?.let { steps -> list.firstOrNull { VolumePatterns.stepsOf(it.pattern) == steps } }

    /** 新增時預設的按法：加加減減沒人用就選它，否則選第一個沒人用的 */
    fun defaultPattern(assistantPattern: String?, list: List<VolumeBinding>): VolumePattern? =
        (listOf(DEFAULT_PATTERN) + VolumePattern.entries).firstOrNull { conflict(it.name, assistantPattern, list, null) == null }

    /** 新增時預設的動作：目錄裡有靈感筆記的快速訪談錄音就選它（正式版優先，其次 LAB 版） */
    fun defaultTarget(packagesWithQuickToggle: List<String>): String? =
        packagesWithQuickToggle.firstOrNull { it == IDEANOTE_PKG }
            ?: packagesWithQuickToggle.firstOrNull { it.startsWith("$IDEANOTE_PKG.") }
}

/**
 * 按法的代碼：內建按法用 [VolumePattern] 名稱（例如 UP2_DOWN2），自訂按法用「SEQ:」加上 + 與 -（例如 SEQ:+-+-）。
 * 自訂按法剛好等於某個內建按法時，一律存成內建的名稱，比對重複時才不會漏掉。
 */
object VolumePatterns {
    const val MIN_STEPS = 3
    const val MAX_STEPS = 6
    private const val SEQ = "SEQ:"

    /** 代碼 → 每一下的方向；不認得或步數不對回 null */
    fun stepsOf(key: String?): List<Int>? {
        if (key == null) return null
        VolumePattern.orNull(key)?.let { return it.steps }
        if (!key.startsWith(SEQ)) return null
        val body = key.removePrefix(SEQ)
        if (body.length !in MIN_STEPS..MAX_STEPS || body.any { it != '+' && it != '-' }) return null
        return body.map { if (it == '+') 1 else -1 }
    }

    fun keyOf(steps: List<Int>): String =
        VolumePattern.entries.firstOrNull { it.steps == steps }?.name
            ?: SEQ + steps.joinToString("") { if (it > 0) "+" else "-" }

    fun isCustom(key: String?): Boolean = key != null && VolumePattern.orNull(key) == null && stepsOf(key) != null

    fun stepsLabel(steps: List<Int>): String = steps.joinToString("、") { if (it > 0) "加" else "減" }

    /** 顯示用，例如「加、減、加、減」；內建按法用原本的名稱（「連按加 3 下」） */
    fun label(key: String?): String = VolumePattern.orNull(key)?.label ?: stepsOf(key)?.let(::stepsLabel) ?: "（不認得的按法）"

    /** 記錄與通知用的短名稱，例如「加減加減」 */
    fun short(key: String?): String = label(key).replace("、", "")

    /**
     * 按 [key] 時要不要多等一下：[others] 裡有按法以它開頭（例如 加減加 與 加減加減），
     * 按完 [key] 後要等 [VolumeGestureDispatcher.settleFor] 確認沒有再按才執行。回傳以它開頭的那些按法。
     */
    fun extendedBy(key: String, others: List<String>): List<String> {
        val mine = stepsOf(key) ?: return emptyList()
        return others.filter { o -> stepsOf(o)?.let { it.size > mine.size && it.take(mine.size) == mine } == true }
    }
}

/**
 * 多組音量鍵偵測的分派（純邏輯，倬 2026-12-12 改成支援自訂按法）：
 * 「叫出語音總控」與每一組快捷動作共用一串最近按的鍵，每一下都看「最後幾下」符合哪一組（取最長的）。
 * - 符合、而且沒有更長的按法可能接下去 → 馬上執行
 * - 符合、但可能是更長按法的開頭（例如按了 加減加，另外還有 加減加減）→ 先記著，
 *   等 [settleFor] 沒有再按才執行（[pendingDeadline]、[timeout]）；期間又按就重新判斷
 * - 任一組執行後清空，避免同一串按鍵觸發兩件事；同樣的按法有兩組時取清單裡排前面的（叫出語音總控排第一）
 */
class VolumeGestureDispatcher<K>(
    entries: List<Pair<K, List<Int>>>,
    private val gapMs: Long,
    private val totalMs: Long,
) {
    data class Match<K>(val key: K, val steps: List<Int>, val original: Int) {
        val short: String get() = VolumePatterns.stepsLabel(steps).replace("、", "")
    }

    data class Step(val dir: Int, val at: Long, val before: Int)

    private val entries = entries.filter { it.second.isNotEmpty() }
    private val maxLen = this.entries.maxOfOrNull { it.second.size } ?: 0
    private val recent = ArrayDeque<Step>()
    private var lastKnown: Int? = null
    private var pending: Match<K>? = null

    /** 等最後一下之後多久沒再按才執行：比「每一下最長間隔」多 0.1 秒（快速＝1 秒、慢速＝2.6 秒） */
    val settleMs: Long = settleFor(gapMs)

    /** 有一組符合、正在等看看會不會接著按更長的按法：到這個時間（跟 feed 的時間同一把尺）就該呼叫 [timeout] */
    var pendingDeadline: Long? = null
        private set

    /** 正在等的那一組（記錄用） */
    val pendingMatch: Match<K>? get() = pending

    val isEmpty: Boolean get() = entries.isEmpty()

    /** 按鍵事件（音量還沒變）用；回傳現在就要執行的那一組 */
    fun feed(before: Int, after: Int, at: Long): Match<K>? {
        val dir = Integer.signum(after - before)
        if (dir == 0 || entries.isEmpty()) return null
        // 等待時間已過、計時器還沒跑到：先把等著的那一組交出去，這一下算新的開始
        val expired = timeout(at)
        recent.lastOrNull()?.let { if (at - it.at > gapMs) recent.clear() }
        recent.addLast(Step(dir, at, before))
        while (recent.size > maxLen) recent.removeFirst()
        if (expired != null) return expired
        return evaluate(at)
    }

    /** 系統音量廣播用：這一筆的「變化前音量」跟上次看到的不同，表示中間漏了一下，先補回那一下 */
    fun feedObserved(before: Int, after: Int, at: Long): Match<K>? {
        val last = lastKnown
        if (last != null && last != before) {
            lastKnown = after
            feed(last, before, at - 1)?.let { return it }
        }
        lastKnown = after
        return feed(before, after, at)
    }

    /** 等待時間到了：回傳等著的那一組（並清空），還沒到或沒有在等回 null */
    fun timeout(now: Long): Match<K>? {
        val m = pending ?: return null
        val d = pendingDeadline ?: return null
        if (now < d) return null
        reset()
        return m
    }

    /** 自己調整音量（還原）後同步，避免被當成漏掉的一下 */
    fun sync(volume: Int) {
        lastKnown = volume
    }

    fun reset() {
        recent.clear()
        pending = null
        pendingDeadline = null
    }

    private fun tailDirs(n: Int): List<Int> = recent.toList().takeLast(n).map { it.dir }

    /** 最後 n 下從第一下到現在花的時間 */
    private fun span(n: Int, at: Long): Long = at - recent.elementAt(recent.size - n).at

    private fun evaluate(at: Long): Match<K>? {
        var best: Pair<K, List<Int>>? = null
        for (e in entries) {
            val n = e.second.size
            if (n > recent.size || tailDirs(n) != e.second) continue
            if (span(n, at) > VolumeGestureDetector.totalFor(totalMs, n)) continue
            if (best == null || n > best.second.size) best = e
        }
        if (best == null) {
            // 正在等的那一組被接下來的按鍵推翻了（按的不是它，也還沒湊成別組）
            pending = null
            pendingDeadline = null
            return null
        }
        val n = best.second.size
        val match = Match(best.first, best.second, recent.elementAt(recent.size - n).before)
        // 最後 k 下（k ≥ n）是不是某個更長按法的開頭：是的話先等等看
        val canGrow = entries.any { (_, steps) ->
            (n until minOf(recent.size, steps.size - 1) + 1).any { k ->
                k < steps.size && tailDirs(k) == steps.take(k) && span(k, at) <= VolumeGestureDetector.totalFor(totalMs, steps.size)
            }
        }
        if (!canGrow) {
            reset()
            return match
        }
        pending = match
        pendingDeadline = at + settleMs
        return null
    }

    companion object {
        fun <K> of(entries: List<Pair<K, VolumePattern>>, speed: VolumeSpeed) =
            VolumeGestureDispatcher(entries.map { it.first to it.second.steps }, speed.gapMs, speed.totalMs)

        fun <K> ofSteps(entries: List<Pair<K, List<Int>>>, speed: VolumeSpeed) =
            VolumeGestureDispatcher(entries, speed.gapMs, speed.totalMs)

        fun settleFor(gapMs: Long): Long = gapMs + 100
    }
}
