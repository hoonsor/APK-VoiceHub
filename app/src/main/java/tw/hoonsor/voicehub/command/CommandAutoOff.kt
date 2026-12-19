package tw.hoonsor.voicehub.command

/**
 * 指令模式自動關閉的期限計算（v0.46.0，倬 2026-12-19）。
 *
 * - 打開指令模式：期限＝現在＋[idleMs]（預設 1 分鐘）。
 * - 指令執行成功（v0.46.1 倬 2026-12-20：只有成功才算；失敗、沒執行、「不是指令」都不延長）：
 *   期限＝max(原期限, 現在＋[extendMs])（預設 3 分鐘）。例：開啟後 45 秒說指令 → 3 分 45 秒關閉。
 * - 暫停中（對話畫面、通話）不關；恢復收音時期限至少再給 [idleMs]。
 * - [idleMs] ≤ 0 代表不自動關閉，期限回 [NEVER]。
 *
 * 時間用 SystemClock.elapsedRealtime()（毫秒），這裡只做純計算，方便單元測試。
 */
object CommandAutoOff {
    const val NEVER = Long.MAX_VALUE

    /** 設定頁選項（分鐘）；0＝不自動關閉 */
    val IDLE_CHOICES = listOf(0, 1, 2, 3, 5, 10, 30)
    val EXTEND_CHOICES = listOf(1, 2, 3, 5, 10, 30)
    const val DEF_IDLE_MIN = 1
    const val DEF_EXTEND_MIN = 3

    fun minutesToMs(min: Int): Long = min.coerceAtLeast(0) * 60_000L

    /** 打開（或從暫停恢復）：期限至少是現在＋idle */
    fun onStart(deadline: Long, now: Long, idleMs: Long): Long =
        if (idleMs <= 0) NEVER else maxOf(if (deadline == NEVER) 0 else deadline, now + idleMs)

    /** 說了指令：期限延到現在＋extend，比原期限短就不縮 */
    fun onCommand(deadline: Long, now: Long, idleMs: Long, extendMs: Long): Long =
        if (idleMs <= 0 || deadline == NEVER) NEVER else maxOf(deadline, now + extendMs.coerceAtLeast(0))

    /** 設定改了：從現在重新算一次 idle */
    fun onSettingsChanged(now: Long, idleMs: Long): Long = if (idleMs <= 0) NEVER else now + idleMs

    /** 指令是否算數（會延長期限）：只有執行成功 */
    fun counts(outcome: tw.hoonsor.voicehub.agent.Orchestrator.CommandOutcome): Boolean =
        outcome is tw.hoonsor.voicehub.agent.Orchestrator.CommandOutcome.Done

    fun label(min: Int): String = if (min <= 0) "不自動關閉" else "$min 分鐘"
}
