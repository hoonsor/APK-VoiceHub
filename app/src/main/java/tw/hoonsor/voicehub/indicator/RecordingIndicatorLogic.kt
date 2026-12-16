package tw.hoonsor.voicehub.indicator

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 錄音膠囊的純邏輯（不碰 Android 類別，JVM 單元測試用）。
 * 廣播契約見 docs/AGENT_PROTOCOL.md 附錄「錄音指示廣播」。
 */
internal object RecordingIndicatorLogic {

    const val ACTION = "tw.hoonsor.action.RECORDING_INDICATOR"
    const val EXTRA_STATE = "state"
    const val EXTRA_SOURCE = "source"
    const val EXTRA_LABEL = "label"
    const val EXTRA_STARTED_AT = "startedAt"
    const val EXTRA_OFFSET_DP = "offsetDp"
    /** 選填（向後相容）：true＝暫停中，時間停住、紅點改成不閃的灰點 */
    const val EXTRA_PAUSED = "paused"
    /** 選填（向後相容）：送出當下已錄了多少毫秒；有給就以它為準，不用 startedAt 算 */
    const val EXTRA_ELAPSED_MS = "elapsedMs"

    /** 回覆碼：1＝語音總控有畫（或已收起），0＝畫不了，請對方自己畫 */
    const val RESULT_DRAWN = 1
    const val RESULT_CANNOT = 0

    /** 對方每 10 秒送 heartbeat；35 秒沒任何訊息就當對方被殺掉，收起它的膠囊 */
    const val TIMEOUT_MS = 35_000L
    /** 加視窗失敗後這段時間內的 start／heartbeat 直接回 0（讓對方自己畫），之後再試 */
    const val FAIL_BACKOFF_MS = 30_000L
    /** 自動位置：膠囊右緣離鏡頭孔左緣的距離 */
    const val HOLE_MARGIN_DP = 6f
    /** 指令膠囊顯示時，錄音膠囊放到狀態列下方多少 dp */
    const val BELOW_STATUS_DP = 2f
    /** 同時有多個來源（都是自動位置）時，膠囊之間的間距 */
    const val STACK_GAP_DP = 6f

    enum class State { START, HEARTBEAT, STOP }

    fun parseState(s: String?): State? = when (s?.trim()?.lowercase()) {
        "start" -> State.START
        "heartbeat" -> State.HEARTBEAT
        "stop" -> State.STOP
        else -> null
    }

    /**
     * 一個來源的最新訊息。時間點都用兩個時鐘記：
     * - [startedAt]、[receivedWall] 是 System.currentTimeMillis()（對方送的是牆上時間）
     * - [receivedMono] 是 SystemClock.elapsedRealtime()（算「收到後經過多久」，不受改時間影響）
     */
    data class Entry(
        val source: String,
        val label: String,
        val startedAt: Long,
        val offsetDp: Int,
        val paused: Boolean,
        /** null＝對方沒給，用 startedAt 算 */
        val elapsedMs: Long?,
        val receivedWall: Long,
        val receivedMono: Long,
    )

    /**
     * 目前要顯示的經過毫秒數。
     * - 有 elapsedMs：收到時的 elapsedMs ＋（沒暫停的話）收到後經過的毫秒。
     * - 沒有：nowWall − startedAt；暫停時停在收到當下的值。
     * 負數（時鐘不準）一律當 0。
     */
    fun elapsedMs(e: Entry, nowWall: Long, nowMono: Long): Long {
        val since = (nowMono - e.receivedMono).coerceAtLeast(0L)
        val v = if (e.elapsedMs != null) {
            e.elapsedMs + if (e.paused) 0L else since
        } else {
            if (e.startedAt <= 0L) 0L
            else if (e.paused) e.receivedWall - e.startedAt
            else nowWall - e.startedAt
        }
        return v.coerceAtLeast(0L)
    }

    /** m:ss；滿一小時改 h:mm:ss */
    fun formatElapsed(ms: Long): String {
        val total = (ms.coerceAtLeast(0L) / 1000L)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    /**
     * 量寬度用的「樣板」：把數字都換成 0（等寬數字下寬度只跟位數有關），
     * 膠囊寬度只在位數改變時（9:59→10:00、59:59→1:00:00）才變。
     */
    fun widthTemplate(text: String): String = text.map { if (it.isDigit()) '0' else it }.joinToString("")

    /** 這個來源是不是太久沒消息了 */
    fun isTimedOut(lastMono: Long, nowMono: Long, timeoutMs: Long = TIMEOUT_MS): Boolean = nowMono - lastMono >= timeoutMs

    /**
     * 膠囊上緣：平常用指令膠囊的同一個 frame top（和鏡頭孔同高）；
     * 指令膠囊顯示中「而且水平上和這顆錄音膠囊重疊（含 [marginPx] 間距）」才放到狀態列正下方。
     * [commandSpan] 為 null＝指令膠囊沒顯示。
     */
    fun top(
        frameTop: Int, statusH: Int, belowGapPx: Int,
        left: Int, width: Int, commandSpan: IntRange?, marginPx: Int,
    ): Int {
        val s = commandSpan ?: return frameTop
        val overlap = left < s.last + 1 + marginPx && left + width + marginPx > s.first
        return if (overlap) statusH + belowGapPx else frameTop
    }

    /**
     * 各膠囊的視窗左緣（像素）。[widths] 與 [offsetsDp] 一一對應（依開始順序排好）。
     * - offsetDp ≥ 0：左緣＝offsetDp 換成像素。
     * - offsetDp = −1（自動）：有鏡頭孔 → 第一個的右緣＝孔左緣 − [holeMarginPx]；
     *   沒有孔 → 第一個以螢幕寬 1/4 處置中。後面的自動膠囊依序往左排（間距 [stackGapPx]），不疊在一起。
     * 最後都夾在螢幕內。
     */
    fun lefts(
        widths: List<Int>, offsetsDp: List<Int>, density: Float,
        screenW: Int, holeLeft: Int?, holeMarginPx: Int, stackGapPx: Int,
    ): List<Int> {
        require(widths.size == offsetsDp.size)
        var autoRight: Int? = null   // 下一個自動膠囊的右緣
        return widths.indices.map { i ->
            val w = widths[i]
            val raw = if (offsetsDp[i] >= 0) {
                (offsetsDp[i] * density).roundToInt()
            } else {
                val l = when {
                    autoRight != null -> autoRight!! - w
                    holeLeft != null -> holeLeft - holeMarginPx - w
                    else -> (screenW / 4f - w / 2f).roundToInt()
                }
                autoRight = l - stackGapPx
                l
            }
            raw.coerceIn(0, max(0, screenW - w))
        }
    }

    /** 偵測紀錄用的短名稱：只留套件名最後一段（例如 tw.hoonsor.ideanote.lab → ideanote.lab） */
    fun shortSource(source: String): String =
        source.removePrefix("tw.hoonsor.").ifBlank { source }
}
