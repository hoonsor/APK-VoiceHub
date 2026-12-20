package tw.hoonsor.voicehub.voice

/** 音量鍵手勢的按法；steps 是每一下的方向（+1＝加、-1＝減） */
enum class VolumePattern(val label: String, val steps: List<Int>) {
    UP_DOWN_UP("加、減、加", listOf(1, -1, 1)),
    DOWN_UP_DOWN("減、加、減", listOf(-1, 1, -1)),
    UP3("連按加 3 下", listOf(1, 1, 1)),
    DOWN3("連按減 3 下", listOf(-1, -1, -1)),
    /** 4 下；跟上面任何一種都不會互相誤判（不是彼此的開頭、結尾或中間一段），快捷動作預設用它 */
    UP2_DOWN2("加、加、減、減", listOf(1, 1, -1, -1)),
    ;

    /** 記錄與通知用的短名稱，例如「加加減減」 */
    val short: String get() = label.replace("、", "")

    companion object {
        fun of(name: String?) = entries.firstOrNull { it.name == name } ?: UP_DOWN_UP
        /** 找不到回 null（快捷動作用：存了不認得的按法就不偵測，不要默默變成別的按法） */
        fun orNull(name: String?) = entries.firstOrNull { it.name == name }
    }
}

/**
 * 3 下要多快按完：快＝手機側鍵；慢＝藍牙耳機（ColorOS 會延遲 1～3 秒才把耳機的音量變化送到）。
 * 超過 3 下的按法，整組時間依步數放寬（見 [VolumeGestureDetector.totalFor]）。
 */
enum class VolumeSpeed(val label: String, val gapMs: Long, val totalMs: Long) {
    FAST("快（2 秒內）", 900, 2000),
    SLOW("慢（5 秒內，藍牙耳機用）", 2500, 5000),
    ;

    companion object {
        fun of(name: String?) = entries.firstOrNull { it.name == name } ?: FAST
    }
}

/**
 * 純邏輯：依音量變化事件判斷有沒有按出指定手勢（不碰 Android，JVM 測試直接跑）。
 * 每一下之間不能超過 [gapMs]，整組不能超過 [totalMs]（以 3 下為準，4 下以上依步數放寬）；
 * 比對成功就清空，避免第 4 下又觸發。
 */
class VolumeGestureDetector(
    val pattern: VolumePattern,
    private val gapMs: Long = 900,
    totalMs: Long = 2000,
) {
    constructor(pattern: VolumePattern, speed: VolumeSpeed) : this(pattern, speed.gapMs, speed.totalMs)

    /** 這個按法實際允許的整組時間 */
    val limitMs: Long = totalFor(totalMs, pattern.steps.size)

    data class Step(val dir: Int, val at: Long, val before: Int)

    private val recent = ArrayDeque<Step>()
    /** 上一次看到的音量；用來補回被系統合併掉的變化 */
    private var lastKnown: Int? = null

    /** 回傳成功時這組手勢第一下之前的音量（用來還原），沒成功回 null */
    fun feed(before: Int, after: Int, at: Long): Int? {
        val dir = Integer.signum(after - before)
        if (dir == 0) return null
        recent.lastOrNull()?.let { if (at - it.at > gapMs) recent.clear() }
        recent.addLast(Step(dir, at, before))
        while (recent.size > pattern.steps.size) recent.removeFirst()
        while (recent.isNotEmpty() && at - recent.first().at > limitMs) recent.removeFirst()
        if (recent.map { it.dir } != pattern.steps) return null
        val original = recent.first().before
        recent.clear()
        return original
    }

    /**
     * 給系統音量廣播用。廣播在 APP 忙或被凍結時只會留最新一筆，前面的變化會被蓋掉；
     * 這一筆的「變化前音量」跟上次看到的不同，就表示中間漏了一下，先補回那一下再算這一下。
     */
    fun feedObserved(before: Int, after: Int, at: Long): Int? {
        val last = lastKnown
        if (last != null && last != before) {
            lastKnown = after
            feed(last, before, at - 1)?.let { return it }
        }
        lastKnown = after
        return feed(before, after, at)
    }

    /** 自己調整音量（還原）後同步，避免被當成漏掉的一下 */
    fun sync(volume: Int) {
        lastKnown = volume
    }

    fun reset() = recent.clear()

    companion object {
        /** 整組時間上限：3 下以內照設定；更多下依步數放寬（totalMs × 步數 ÷ 3），4 下快速＝2.66 秒、慢速＝6.66 秒 */
        fun totalFor(totalMs: Long, steps: Int): Long = if (steps <= 3) totalMs else totalMs * steps / 3
    }
}

/**
 * 純邏輯：手勢成功後「什麼時候、要不要」把音量還原（不碰 Android，JVM 測試直接跑）。
 * 背景：按鍵事件比音量變化早到；ColorOS 還可能等按鍵放開才改音量。v0.46.1 以前固定 0.25 秒後還原，
 * 常常被最後一下蓋掉（手機 Log：按「加減加」從 49 開始，按完還是 59）。
 * 做法：按鍵還按著就等放開後 [afterUpMs]；沒有按鍵事件（音量廣播、藍牙耳機）等 [noKeyMs]；
 * 收不到放開最多等 [maxWaitMs]。設好後 [verifyMs] 再檢查，被蓋掉就再設，最多 [maxTries] 次。
 */
class VolumeRestorePlan(
    val afterUpMs: Long = 200,
    val noKeyMs: Long = 250,
    val maxWaitMs: Long = 1500,
    val verifyMs: Long = 600,
    val maxTries: Int = 3,
) {
    /** 等著要還原成的音量；null＝沒有要還原 */
    var target: Int? = null
        private set
    /** 已經設過幾次 */
    var tries = 0
        private set
    /** 實體音量鍵是否還按著（只有無障礙服務收得到按鍵） */
    var keyHeld = false
        private set

    /** 檢查結果 */
    enum class Verify { DONE, RETRY, GAVE_UP, NONE }

    /** 手勢成功：回傳多久後呼叫 [apply] */
    fun start(original: Int): Long {
        target = original
        tries = 0
        return if (keyHeld) maxWaitMs else noKeyMs
    }

    /** 按下音量鍵；回傳 true＝已經還原過又按了新的一下，是使用者要調音量，取消後續補設 */
    fun keyDown(): Boolean {
        keyHeld = true
        if (target != null && tries > 0) {
            target = null
            return true
        }
        return false
    }

    /** 放開音量鍵；還沒還原過就回傳多久後呼叫 [apply]，否則 null */
    fun keyUp(): Long? {
        val wasHeld = keyHeld
        keyHeld = false
        return if (wasHeld && target != null && tries == 0) afterUpMs else null
    }

    /** 到時間了：回傳要設成的音量（已經是目標就回 null，不用設）；沒有要還原也回 null */
    fun apply(current: Int): Int? {
        val t = target ?: return null
        tries++
        return if (current != t) t else null
    }

    /** 設好後檢查 */
    fun verify(current: Int): Verify {
        val t = target ?: return Verify.NONE
        if (current == t) {
            target = null
            return Verify.DONE
        }
        if (tries >= maxTries) {
            target = null
            return Verify.GAVE_UP
        }
        return Verify.RETRY
    }

    /** 整段還原最多會忽略多久的音量變化（自己設的音量會再收到廣播） */
    val ignoreMs: Long get() = maxWaitMs + verifyMs * maxTries
}
