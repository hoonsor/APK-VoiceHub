package tw.hoonsor.voicehub.indicator

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import tw.hoonsor.voicehub.assistant.VolumeAccessibilityService
import tw.hoonsor.voicehub.assistant.VolumeGestureService
import tw.hoonsor.voicehub.command.CapsuleGeometry
import tw.hoonsor.voicehub.command.CapsuleScreen
import tw.hoonsor.voicehub.command.CapsuleStyle
import tw.hoonsor.voicehub.command.CommandCapsule
import tw.hoonsor.voicehub.indicator.RecordingIndicatorLogic.State
import kotlin.math.roundToInt

/**
 * 替其他 Hoonsor APP（目前是靈感筆記）畫錄音膠囊的管理者：每個來源（source 套件名）一個膠囊。
 *
 * - 垂直位置和指令膠囊（有無障礙服務時）一樣：中心在鏡頭孔 centerY，高度用指令膠囊同一套算法與設定頁的高度、上下微調。
 * - 指令膠囊正在顯示時讓位到狀態列正下方；指令膠囊收起時立刻回原位。
 * - 35 秒沒收到某來源的任何訊息就收起它的膠囊（對方被殺掉時的保險）。
 * - 只記來源、開始／結束、畫不了的原因；不碰錄音內容（廣播裡本來就沒有）。
 * - 所有方法都必須在主執行緒呼叫。
 */
internal object RecordingIndicator {

    private val main = Handler(Looper.getMainLooper())
    /** 依開始順序排（自動位置時，先開始的離鏡頭孔最近） */
    private val entries = LinkedHashMap<String, RecordingIndicatorLogic.Entry>()
    private val lastMsgMono = HashMap<String, Long>()
    private val capsules = HashMap<String, RecordingCapsule>()
    /** 膠囊屬於哪個無障礙服務實體；服務重啟後舊視窗已被系統拿掉，要重建 */
    private var owner: VolumeAccessibilityService? = null
    /** 加視窗失敗的來源 → 到什麼時候（elapsedRealtime）以前直接回 0。接收器在背景執行緒時也會讀，用 @Volatile 的不可變 Map */
    @Volatile private var failedUntil: Map<String, Long> = emptyMap()
    /** 每個來源最後一次記下的「畫不了」原因，避免每 10 秒 heartbeat 都記一筆 */
    private val lastFailReason = HashMap<String, String>()

    private val watchdog = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            lastMsgMono.filter { RecordingIndicatorLogic.isTimedOut(it.value, now) }.keys.toList().forEach { src ->
                log("${short(src)} 超過 ${RecordingIndicatorLogic.TIMEOUT_MS / 1000} 秒沒消息，自動收起錄音膠囊")
                drop(src)
            }
            if (entries.isNotEmpty()) main.postDelayed(this, WATCHDOG_MS) else stopTracking()
        }
    }

    /** 接收器不在主執行緒時，用這個先決定回覆碼（不能等主執行緒做完） */
    fun predictResult(state: State, source: String): Int = when {
        state == State.STOP -> RecordingIndicatorLogic.RESULT_DRAWN
        VolumeAccessibilityService.instance == null -> RecordingIndicatorLogic.RESULT_CANNOT
        inBackoff(source) -> RecordingIndicatorLogic.RESULT_CANNOT
        else -> RecordingIndicatorLogic.RESULT_DRAWN
    }

    private fun inBackoff(source: String): Boolean =
        (failedUntil[source] ?: 0L) > SystemClock.elapsedRealtime()

    /** 處理一則廣播；回傳回覆碼（1＝有畫或已收起，0＝畫不了） */
    fun handle(state: State, e: RecordingIndicatorLogic.Entry): Int {
        val src = e.source
        if (state == State.STOP) {
            if (entries.containsKey(src) || capsules.containsKey(src)) log("${short(src)} 停止錄音，收起錄音膠囊")
            drop(src)
            failedUntil = failedUntil - src
            lastFailReason.remove(src)
            return RecordingIndicatorLogic.RESULT_DRAWN
        }
        val svc = VolumeAccessibilityService.instance
        if (svc == null) {
            // 服務沒開：之前畫的（若有）已經跟著服務消失，清掉紀錄，讓對方自己畫
            dropAllCapsules()
            entries.remove(src); lastMsgMono.remove(src)
            fail(src, "語音總控的無障礙服務沒開")
            return RecordingIndicatorLogic.RESULT_CANNOT
        }
        if (inBackoff(src)) {
            // 剛剛加視窗失敗：這段時間由對方自己畫，避免兩邊來回切
            entries.remove(src); lastMsgMono.remove(src)
            return RecordingIndicatorLogic.RESULT_CANNOT
        }
        if (owner !== svc) {
            // 無障礙服務重啟過：舊視窗已被系統拿掉
            dropAllCapsules()
            owner = svc
        }
        val isNew = !capsules.containsKey(src)
        entries[src] = e
        lastMsgMono[src] = SystemClock.elapsedRealtime()
        startTracking()
        if (isNew) {
            val cap = RecordingCapsule(svc, e, style(svc).textSp) { relayout() }
            capsules[src] = cap
            val ok = relayout(addFor = src)
            if (!ok) {
                capsules.remove(src)?.remove()
                entries.remove(src); lastMsgMono.remove(src)
                failedUntil = failedUntil + (src to SystemClock.elapsedRealtime() + RecordingIndicatorLogic.FAIL_BACKOFF_MS)
                fail(src, "加錄音膠囊視窗失敗")
                if (entries.isEmpty()) stopTracking()
                return RecordingIndicatorLogic.RESULT_CANNOT
            }
            lastFailReason.remove(src)
            log(
                if (state == State.START) "${short(src)} 開始錄音，顯示錄音膠囊"
                else "${short(src)} 錄音中（heartbeat），補畫錄音膠囊",
            )
        } else {
            val old = capsules[src]!!.entry
            capsules[src]!!.entry = e
            if (old.paused != e.paused) log("${short(src)} ${if (e.paused) "暫停錄音" else "繼續錄音"}")
            relayout()
        }
        return RecordingIndicatorLogic.RESULT_DRAWN
    }

    /** 重排全部膠囊；[addFor] 不為 null 時順便把那個來源的視窗加上去，回傳是否成功 */
    private fun relayout(addFor: String? = null): Boolean {
        val svc = owner ?: return false
        val wm = svc.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
        val density = svc.resources.displayMetrics.density
        fun dp(v: Float) = (v * density).roundToInt()
        val st = style(svc)
        val probe = CapsuleScreen.probe(wm, density)
        // 垂直：和有無障礙服務時的指令膠囊同一套算法（dx 只影響水平，這裡不用）
        val f = CapsuleGeometry.frame(
            screenW = probe.screenW, statusH = probe.statusH, hole = probe.hole,
            dx = 0, dy = dp(st.dy.toFloat()),
            minH = dp(CommandCapsule.MIN_H_DP), holePadV = dp(6f), holeGapPad = dp(4f),
            belowStatusBar = false,
            height = if (st.heightDp > 0) dp(st.heightDp.toFloat()) else 0,
        )
        val keys = entries.keys.filter { capsules.containsKey(it) }
        val widths = keys.map { capsules[it]!!.widthFor(f.height) }
        val lefts = RecordingIndicatorLogic.lefts(
            widths, keys.map { entries[it]!!.offsetDp }, density, probe.screenW,
            probe.hole?.left, dp(RecordingIndicatorLogic.HOLE_MARGIN_DP), dp(RecordingIndicatorLogic.STACK_GAP_DP),
        )
        var ok = true
        val cmdSpan = if (CommandCapsule.visibleCount > 0) CommandCapsule.span else null
        keys.forEachIndexed { i, k ->
            val cap = capsules[k]!!
            val top = RecordingIndicatorLogic.top(
                f.top, probe.statusH, dp(RecordingIndicatorLogic.BELOW_STATUS_DP),
                lefts[i], widths[i], cmdSpan, dp(RecordingIndicatorLogic.STACK_GAP_DP),
            )
            if (k == addFor && !cap.isAdded) ok = cap.add(lefts[i], top, f.height)
            else cap.place(lefts[i], top, f.height)
        }
        return ok
    }

    private fun style(ctx: Context) =
        CapsuleStyle.load(ctx.getSharedPreferences(CapsuleStyle.PREFS, Context.MODE_PRIVATE))

    private fun drop(src: String) {
        capsules.remove(src)?.remove()
        entries.remove(src)
        lastMsgMono.remove(src)
        if (entries.isEmpty()) stopTracking() else relayout()
    }

    private fun dropAllCapsules() {
        capsules.values.forEach { it.remove() }
        capsules.clear()
        owner = null
    }

    private var tracking = false
    private val onCommandCapsule: () -> Unit = { if (capsules.isNotEmpty()) relayout() }

    private fun startTracking() {
        if (tracking) return
        tracking = true
        CommandCapsule.onVisibilityChanged = onCommandCapsule
        main.postDelayed(watchdog, WATCHDOG_MS)
    }

    private fun stopTracking() {
        tracking = false
        if (CommandCapsule.onVisibilityChanged === onCommandCapsule) CommandCapsule.onVisibilityChanged = null
        main.removeCallbacks(watchdog)
    }

    private fun fail(src: String, reason: String) {
        if (lastFailReason[src] == reason) return
        lastFailReason[src] = reason
        log("${short(src)} 要顯示錄音膠囊但畫不了：$reason（由對方自己畫）")
    }

    private fun short(src: String) = RecordingIndicatorLogic.shortSource(src)

    /** 寫進 設定 › 偵測紀錄，同時寫 APP Log */
    private fun log(msg: String) = VolumeGestureService.log("錄音膠囊：$msg")

    private const val WATCHDOG_MS = 5_000L
}
