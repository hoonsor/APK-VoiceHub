package tw.hoonsor.voicehub.panel

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 按鈕面板浮動視窗的純計算邏輯（不碰 Android API，JVM 測試見 PanelLogicTest）。
 * 位置夾在螢幕內、標題文字、群組循環、拖曳／點擊判斷、危險動作的第二次確認。
 */
object PanelLogic {
    /** 危險動作第二次確認的有效時間 */
    const val CONFIRM_WINDOW_MS = 3_000L

    /** 一次性結果文字在標題列停留的時間 */
    const val MESSAGE_MS = 2_500L

    /** 按鈕外框閃成功／失敗顏色的時間 */
    const val FLASH_MS = 1_000L

    /** 視窗位置（WindowManager 左上角座標，gravity = TOP|START） */
    data class Pos(val x: Int, val y: Int)

    /**
     * 把視窗左上角夾在螢幕內：整個面板不出界，四周留 [margin]。
     * 面板比螢幕還大時貼齊左上（留 margin）。
     */
    fun clamp(x: Int, y: Int, winW: Int, winH: Int, screenW: Int, screenH: Int, margin: Int = 0): Pos {
        val minX = margin
        val minY = margin
        val maxX = max(minX, screenW - winW - margin)
        val maxY = max(minY, screenH - winH - margin)
        return Pos(x.coerceIn(minX, maxX), y.coerceIn(minY, maxY))
    }

    /** 預設位置：螢幕上方水平置中，離頂端 [top] */
    fun defaultPos(winW: Int, winH: Int, screenW: Int, screenH: Int, top: Int, margin: Int = 0): Pos =
        clamp((screenW - winW) / 2, top, winW, winH, screenW, screenH, margin)

    /** 群組顯示名稱：空字串＝全部 */
    fun groupName(group: String): String = group.ifBlank { "全部" }

    /** 標題列中間的文字，例如「全部 · 第 1/3 頁」；page 是 0 起算 */
    fun title(group: String, page: Int, pageCount: Int): String {
        val n = max(1, pageCount)
        val p = page.coerceIn(0, n - 1) + 1
        return "${groupName(group)} · 第 $p/$n 頁"
    }

    /** 點標題文字：在「全部」與各群組之間循環切換 */
    fun nextGroup(current: String, groups: List<String>): String {
        val cycle = listOf("") + groups.filter { it.isNotBlank() }.distinct()
        val i = cycle.indexOf(current)
        return if (i < 0) "" else cycle[(i + 1) % cycle.size]
    }

    /**
     * 開面板或設定改了之後要用哪個群組。
     * - 設定頁的「面板只顯示群組」改過（和上次記住的不同）→ 跟著設定走
     * - 否則沿用上次面板上切到的群組
     * - 群組已經不存在 → 回到設定的群組（它也不存在就回「全部」）
     */
    fun resolveGroup(saved: String?, lastLayoutGroup: String?, layoutGroup: String, groups: List<String>): String {
        val valid = { g: String -> g.isBlank() || g in groups }
        val fallback = if (valid(layoutGroup)) layoutGroup else ""
        if (saved == null || lastLayoutGroup == null || lastLayoutGroup != layoutGroup) return fallback
        return if (valid(saved)) saved else fallback
    }

    /** 手指移動距離沒超過 touchSlop 就算點擊（不算拖曳） */
    fun isTap(dx: Float, dy: Float, touchSlop: Int): Boolean = dx * dx + dy * dy <= touchSlop.toFloat() * touchSlop

    /**
     * 按鈕區左右滑動換頁：往左滑（dx < 0）＝下一頁 +1，往右滑＝上一頁 -1；
     * 水平距離不到 [threshold] 或主要是垂直移動回 0。
     */
    fun swipeDelta(dx: Float, dy: Float, threshold: Int): Int = when {
        abs(dx) < threshold || abs(dx) <= abs(dy) -> 0
        dx < 0 -> 1
        else -> -1
    }

    /** 第一次按危險動作後記住的「待確認」狀態；token 是 NEEDS_CONFIRMATION 回傳的 confirmToken（沒有就 null） */
    data class Arm(val id: String, val atMs: Long, val token: String? = null)

    enum class Decision {
        /** 一般動作：直接執行 */
        EXECUTE,
        /** 危險動作第一次按：只提示「再按一次確認」 */
        ARM,
        /** 3 秒內再按同一顆：使用者已確認，執行 */
        EXECUTE_CONFIRMED,
    }

    /** 按下按鈕要怎麼處理 */
    fun decide(destructive: Boolean, arm: Arm?, id: String, nowMs: Long, windowMs: Long = CONFIRM_WINDOW_MS): Decision = when {
        isArmed(arm, id, nowMs, windowMs) -> Decision.EXECUTE_CONFIRMED
        destructive -> Decision.ARM
        else -> Decision.EXECUTE
    }

    /** 這顆按鈕是否還在「待確認」的有效時間內 */
    fun isArmed(arm: Arm?, id: String, nowMs: Long, windowMs: Long = CONFIRM_WINDOW_MS): Boolean =
        arm != null && arm.id == id && nowMs >= arm.atMs && nowMs - arm.atMs <= windowMs

    enum class Followup {
        /** 使用者已按兩次確認：帶 confirmToken 直接再呼叫一次 */
        RETRY_WITH_TOKEN,
        /** 使用者還沒確認過：記住 token，提示再按一次 */
        ASK_AGAIN,
        /** 沒有 token 或已經帶 token 還是要確認：當失敗處理 */
        FAIL,
    }

    /** 執行結果是 NEEDS_CONFIRMATION 時的下一步 */
    fun onNeedsConfirmation(confirmed: Boolean, usedToken: String?, newToken: String?): Followup = when {
        newToken.isNullOrBlank() -> Followup.FAIL
        !usedToken.isNullOrBlank() -> Followup.FAIL // 帶了 token 還要確認，不再重試避免無限迴圈
        confirmed -> Followup.RETRY_WITH_TOKEN
        else -> Followup.ASK_AGAIN
    }

    /** 標題列要顯示的結果文字 */
    fun resultText(ok: Boolean, label: String, summary: String?, errorMessage: String?, errorCode: String?): String =
        if (ok) summary?.trim().orEmpty().ifBlank { "$label 完成" }
        else errorMessage?.trim().orEmpty().ifBlank { errorCode?.let { "$label 失敗（$it）" } ?: "$label 失敗" }

    fun confirmText(label: String): String = "再按一次確認：$label"

    // ── 直接在面板上調大小（倬 2026-12-07）：拖右下角、或兩指縮放 ──

    const val MIN_SIZE_DP = 40
    const val MAX_SIZE_DP = 128
    const val SIZE_STEP_DP = 4

    /** 夾在 40～128dp、以 4dp 為一格 */
    fun snapSize(dp: Float): Int =
        ((dp / SIZE_STEP_DP).roundToInt() * SIZE_STEP_DP).coerceIn(MIN_SIZE_DP, MAX_SIZE_DP)

    /**
     * 拖右下角：面板寬度變了 dx、高度變了 dy（dp），平均分給每一格。
     * 例如 3 欄 × 2 列往右拖 30dp → 每格約 +5dp（寬度方向 +10、高度方向 0，取平均）。
     */
    fun resizeByDrag(startDp: Int, dxDp: Float, dyDp: Float, cols: Int, rows: Int): Int =
        snapSize(startDp + (dxDp / max(1, cols) + dyDp / max(1, rows)) / 2f)

    /** 兩指縮放：照手指距離的比例放大縮小 */
    fun resizeByPinch(startDp: Int, scale: Float): Int =
        snapSize(startDp * (if (scale.isFinite() && scale > 0f) scale else 1f))

    /** 這個點（相對面板左上角，px）是不是右下角的調整把手 */
    fun inGrip(x: Float, y: Float, w: Int, h: Int, gripPx: Int): Boolean =
        x >= w - gripPx && y >= h - gripPx && x <= w && y <= h

    fun sizeText(dp: Int): String = "按鈕大小 ${dp}dp"

    // ── 拖左右邊框調欄數（倬 2026-12-08）──

    /** 左右邊框可以抓的寬度（從面板邊緣往內算） */
    const val EDGE_DP = 18

    /** 手指按下的位置屬於哪個調整區 */
    enum class Zone { NONE, GRIP, LEFT, RIGHT, BOTTOM, MOVE }

    /**
     * 判斷按下的位置（相對面板左上角，px）：右下角＝調大小把手；
     * 標題列（y < [topPx]，含 ◀ ▶ ✕）＝拖曳移動視窗；
     * 標題列以下、靠左右邊緣 [edgePx] 內＝調欄數；靠下緣＝調列數（左右下角算左右邊框）。
     */
    fun zoneAt(x: Float, y: Float, w: Int, h: Int, gripPx: Int, edgePx: Int, topPx: Int): Zone = when {
        inGrip(x, y, w, h, gripPx) -> Zone.GRIP
        x < 0f || x > w || y < 0f || y > h -> Zone.NONE
        y < topPx -> Zone.MOVE
        x <= edgePx -> Zone.LEFT
        x >= w - edgePx -> Zone.RIGHT
        y >= h - edgePx -> Zone.BOTTOM
        else -> Zone.NONE
    }

    /** 拖曳要不要開始：右下角與標題列任何方向都算；左右邊框要以水平為主、下邊框要以垂直為主 */
    fun dragStarts(zone: Zone, dx: Float, dy: Float, slop: Int): Boolean = when {
        zone == Zone.NONE || isTap(dx, dy, slop) -> false
        zone == Zone.LEFT || zone == Zone.RIGHT -> abs(dx) > abs(dy)
        zone == Zone.BOTTOM -> abs(dy) > abs(dx)
        else -> true
    }

    /**
     * 拖左右邊框：每拖過半格就加減一欄。拖右邊框往右＝加欄；拖左邊框往左＝加欄。
     * [pitchDp]＝一格寬（按鈕＋間距），結果夾在 1～[maxCols]。
     */
    fun colsByDrag(startCols: Int, dxDp: Float, pitchDp: Float, fromLeft: Boolean, maxCols: Int): Int {
        val d = if (fromLeft) -dxDp else dxDp
        val steps = if (pitchDp > 0f && d.isFinite()) (d / pitchDp).roundToInt() else 0
        return (startCols + steps).coerceIn(1, max(1, maxCols))
    }

    /** 螢幕寬度放得下幾欄（最多 [PanelLayout.MAX]），[chromeDp]＝面板左右內距與邊框 */
    fun maxColsFor(screenWdp: Float, sizeDp: Int, gapDp: Float, chromeDp: Float): Int =
        ((screenWdp - chromeDp) / (sizeDp + gapDp)).toInt().coerceIn(1, PanelLayout.MAX)

    fun colsText(cols: Int, rows: Int): String = "一頁 $cols 欄 × $rows 列"

    /**
     * 標題列放得下什麼就顯示什麼（倬 2026-12-08：窄的時候只留 ◀ ▶ ✕）：
     * 「全部 · 第 1/3 頁」→「全部 1/3」→「1/3」→ 不顯示。
     * [measure] 回傳文字寬度（px），[availPx] 是標題可用寬度。
     */
    fun fitTitle(group: String, page: Int, pageCount: Int, availPx: Float, measure: (String) -> Float): String {
        val n = max(1, pageCount)
        val p = page.coerceIn(0, n - 1) + 1
        val candidates = buildList {
            add(title(group, page, pageCount))
            add(if (n > 1) "${groupName(group)} $p/$n" else groupName(group))
            if (n > 1) add("$p/$n")
        }
        return candidates.firstOrNull { measure(it) <= availPx } ?: ""
    }
}
