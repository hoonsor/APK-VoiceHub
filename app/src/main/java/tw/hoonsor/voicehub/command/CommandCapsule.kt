package tw.hoonsor.voicehub.command

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Matrix
import android.graphics.LinearGradient
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import tw.hoonsor.voicehub.assistant.VolumeAccessibilityService
import tw.hoonsor.voicehub.command.CommandBubble.Companion.hsl
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 膠囊的純計算（不碰 Android 類別，方便 JVM 單元測試）。
 * 座標一律是螢幕像素；Box 用自己的資料類別，因為 android.graphics.Rect 在 JVM 測試裡是空殼。
 */
internal object CapsuleGeometry {

    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
        val centerX get() = (left + right) / 2f
        val centerY get() = (top + bottom) / 2f
    }

    /**
     * 膠囊的位置：中心點、高度、中間要留給鏡頭孔的寬度（不畫字）。
     * top＝視窗上緣（已把「沒有 cutout／不能蓋狀態列」的情況算進去）。
     */
    data class Frame(val centerX: Float, val centerY: Float, val height: Int, val gap: Int, val top: Int)

    /**
     * 從 displayCutout.boundingRects 挑出「螢幕正上方的鏡頭孔」：
     * 只看 top 小於 [maxTop] 的矩形（橫向時側邊的瀏海不算），取 top 最小、再取最靠近水平中央的。
     */
    fun pickHole(rects: List<Box>, screenW: Int, maxTop: Int): Box? =
        rects.filter { it.width > 0 && it.height > 0 && it.top < maxTop }
            .minWithOrNull(compareBy<Box>({ it.top }, { abs(it.centerX - screenW / 2f) }))

    /**
     * 算膠囊位置。
     * - 有鏡頭孔：中心＝鏡頭孔中心；高度＝max(孔高＋[holePadV]，[minH])；中間留孔寬＋兩側各 [holeGapPad]。
     * - 沒有鏡頭孔：中心 x＝螢幕中央，中心 y＝狀態列高度一半，中間不留空。
     * - [belowStatusBar]（沒有無障礙服務、只能用一般上層視窗時）：膠囊上緣放在狀態列正下方。
     * dx、dy 是使用者微調（像素）。上緣夾在 0 以上，避免孔很靠上時膠囊被螢幕邊切掉。
     */
    fun frame(
        screenW: Int, statusH: Int, hole: Box?,
        dx: Int, dy: Int, minH: Int, holePadV: Int, holeGapPad: Int,
        belowStatusBar: Boolean,
        height: Int = 0, gapOverride: Int = -1,
    ): Frame {
        val h: Int
        val gap: Int
        val cx: Float
        var cy: Float
        if (hole != null && !belowStatusBar) {
            h = if (height > 0) height else max(hole.height + holePadV, minH)
            gap = if (gapOverride >= 0) gapOverride else hole.width + 2 * holeGapPad
            cx = hole.centerX + dx
            cy = hole.centerY + dy
        } else if (hole != null) {
            // 放在狀態列下面時已經不跟孔同高，但仍水平對齊孔，中間不必留空
            h = if (height > 0) height else minH
            gap = 0
            cx = hole.centerX + dx
            cy = statusH + h / 2f + dy
        } else {
            h = if (height > 0) height else minH
            gap = if (gapOverride >= 0) gapOverride else 0
            cx = screenW / 2f + dx
            cy = (if (belowStatusBar) statusH + h / 2f else statusH / 2f) + dy
        }
        var top = (cy - h / 2f).roundToInt()
        if (top < 0) {
            top = 0
            cy = h / 2f
        }
        return Frame(cx, cy, h, gap, top)
    }

    /**
     * 膠囊總寬：左右兩側取較寬的一側（鏡頭孔才會在正中間），
     * 每側＝內容＋外側留白＋靠孔留白；再夾在 [minW]～[maxW]。
     */
    fun capsuleWidth(gap: Int, leftContent: Float, rightContent: Float, padOuter: Float, padInner: Float, minW: Float, maxW: Float): Float {
        val side = max(leftContent, rightContent) + padOuter + padInner
        return max(minW, gap + 2 * side).coerceAtMost(maxW)
    }

    /**
     * v0.35.2：兩側各自貼合內容（倬 2026-12-12：膠囊太寬）。回傳（左側寬, 右側寬），不含中間鏡頭孔的 [gap]。
     * 總寬不到 [minW] 時兩側平均補；超過 [maxW] 時先縮較寬的一側。
     */
    fun sides(
        gap: Int, leftContent: Float, rightContent: Float, padOuter: Float, padInner: Float, minW: Float, maxW: Float,
        maxLeft: Float = Float.MAX_VALUE, maxRight: Float = Float.MAX_VALUE,
    ): Pair<Float, Float> {
        var l = leftContent + padOuter + padInner
        var r = rightContent + padOuter + padInner
        val total = gap + l + r
        if (total < minW) { val add = (minW - total) / 2f; l += add; r += add }
        var over = gap + l + r - maxW
        if (over > 0f) {
            val big = if (l >= r) 0 else 1
            val bigW = if (big == 0) l else r
            val smallW = if (big == 0) r else l
            val cut = min(over, bigW - smallW)
            if (big == 0) l -= cut else r -= cut
            over -= cut
            if (over > 0f) { l -= over / 2f; r -= over / 2f }
        }
        // 不能超出螢幕：一側太長就截在螢幕邊（文字會變成「…」）
        return min(l, maxLeft) to min(r, maxRight)
    }

    /**
     * 有些手機回報的鏡頭孔矩形從螢幕最上緣開始、比真正的孔高很多（打孔是圓的）。
     * 矩形明顯比寬還高（超過 1.3 倍）時，當成貼在矩形底部、直徑＝寬度的圓。
     */
    fun normalizeHole(b: Box): Box =
        if (b.width > 0 && b.height > b.width * 1.3f) Box(b.left, b.bottom - b.width, b.right, b.bottom) else b

    /** 視窗左上角 x：讓膠囊中心落在 centerX；夾在螢幕內（微調過頭時寧可偏一點也不要出界）。 */
    fun windowX(centerX: Float, winW: Int, screenW: Int): Int =
        (centerX - winW / 2f).roundToInt().coerceIn(0, max(0, screenW - winW))

    /**
     * v0.38.1：結果太長時文字慢慢往左捲（倬 2026-12-14：長結果時膠囊拉長跑出畫面）。
     * 回傳這一刻要往左移多少像素：先停 [delayMs]，再以 [pxPerSec] 捲到底後停住。
     */
    fun marqueeOffset(overflow: Float, elapsedMs: Long, delayMs: Long, pxPerSec: Float): Float =
        if (overflow <= 0f || elapsedMs <= delayMs) 0f else min(overflow, (elapsedMs - delayMs) * pxPerSec / 1000f)

    /** 結果要顯示多久：捲完後再停 [holdMs]，至少 [minMs]。 */
    fun resultDuration(overflow: Float, minMs: Long, delayMs: Long, pxPerSec: Float, holdMs: Long): Long =
        if (overflow <= 0f) minMs else max(minMs, delayMs + (overflow / pxPerSec * 1000f).toLong() + holdMs)

    fun stripPrefix(text: String?, prefix: String): String = text.orEmpty().removePrefix(prefix).trim()

    /** 「通話中，暫停」→「通話中」；沒有原因 → 空字串 */
    fun pausedLabel(reason: String?): String = reason.orEmpty().removeSuffix("，暫停").trim()

    /** 成功時右邊顯示什麼：結果太空泛（「完成」之類）就改顯示聽到的話。 */
    fun successText(heard: String?, result: String?): String {
        val r = result.orEmpty().trim()
        return if (r.isEmpty() || r in GENERIC_RESULTS) heard.orEmpty().trim() else r
    }

    private val GENERIC_RESULTS = setOf("完成", "成功", "好", "好的", "OK", "ok", "已完成", "已執行", "執行完成")
}

/**
 * 指令模式的「上方膠囊」：跟鏡頭孔同高、水平置中包住鏡頭孔（像流體雲／動態島），取代舊的浮動圓點 [CommandBubble]。
 *
 * - 左邊：狀態圖示＋短字；右邊：聽到的中文、結果或音量條；中間留鏡頭孔寬度不畫字。
 * - 點一下膠囊 → 正下方展開小卡片（聽到、結果、暫停原因、「關閉指令模式」按鈕）；再點一下或 5 秒沒動作收起。
 * - 有語音總控的無障礙服務時用 TYPE_ACCESSIBILITY_OVERLAY（蓋得住狀態列與鎖定畫面）；
 *   沒有就用 TYPE_APPLICATION_OVERLAY 放在狀態列正下方；加不上去就安靜放棄。
 * - 所有方法都必須在主執行緒呼叫。
 */
class CommandCapsule(private val ctx: Context, private val onClose: () -> Unit) : CommandIndicator {

    private val prefs = ctx.getSharedPreferences(CapsuleStyle.PREFS, Context.MODE_PRIVATE)
    /** 設定頁的滑桿值；computeFrame 時重讀 */
    private var style = CapsuleStyle.load(prefs)
    private val handler = Handler(Looper.getMainLooper())

    // 視窗（show 時決定用哪個 WindowManager，hide 時從同一個拿掉）
    private var wm: WindowManager? = null
    private var winCtx: Context = ctx
    private var winType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    private var capsuleView: CapsuleView? = null
    private var capsuleLp: WindowManager.LayoutParams? = null
    private var frame: CapsuleGeometry.Frame? = null
    private var screenW = 0

    // 卡片
    private var cardView: LinearLayout? = null
    private var cardHeard: TextView? = null
    private var cardResult: TextView? = null
    private var cardReason: TextView? = null
    private val hideCardRunnable = Runnable { hideCard() }

    // 狀態
    private var baseState = BubbleState.LISTENING      // 持續狀態
    private var flashState: BubbleState? = null        // 結果顯示中（2.5 秒）
    private var flashStartMs = 0L
    /** 結果至少顯示多久（設定頁預覽會拉長） */
    private var flashHoldMs = RESULT_MS
    private var level = 0f
    private var smoothLevel = 0f
    private var lastHeard: String? = null
    private var lastResult: String? = null
    private var pausedReason: String? = null
    private val endFlashRunnable = Runnable {
        flashState = null
        onDisplayChanged()
    }

    // 寬度與底色動畫
    private var curW = 0f
    private var targetW = 0f
    /** 膠囊中心相對鏡頭孔中心往右偏多少（兩側內容不一樣寬時，膠囊不再左右對稱） */
    private var curShift = 0f
    private var targetShift = 0f
    private var curBg = Color.BLACK
    private var curBorder = BORDER_DARK
    private var widthAnim: ValueAnimator? = null
    /** 右側文字比可用寬度多出多少像素（>0 時捲動） */
    private var rightOverflow = 0f

    private val density get() = winCtx.resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density

    private val displayState: BubbleState get() = flashState ?: baseState

    // ───────────────────────── 公開介面 ─────────────────────────

    override fun show() {
        if (capsuleView != null) return
        val svc = VolumeAccessibilityService.instance
        if (svc != null && tryAdd(svc, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)) return
        tryAdd(ctx, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)  // 失敗就安靜放棄
    }

    override fun hide() {
        widthAnim?.removeAllListeners(); widthAnim?.cancel(); widthAnim = null
        handler.removeCallbacks(hideCardRunnable)
        hideCard()
        capsuleView?.let { v -> runCatching { wm?.removeView(v) } }
        capsuleView = null
        capsuleLp = null
        wm = null
    }

    override fun setState(state: BubbleState) {
        when (state) {
            BubbleState.SUCCESS, BubbleState.NOT_COMMAND, BubbleState.FAILED, BubbleState.BLOCKED -> {
                flashState = state
                flashStartMs = SystemClock.uptimeMillis()
                flashHoldMs = RESULT_MS
                handler.removeCallbacks(endFlashRunnable)
                handler.postDelayed(endFlashRunnable, RESULT_MS)
            }
            else -> baseState = state  // 結果顯示中收到持續狀態：只更新顯示完要回去的狀態
        }
        onDisplayChanged()
    }

    override fun setLevel(level: Float) {
        this.level = level.coerceIn(0f, 1f)
    }

    override fun setLast(heard: String, result: String) {
        lastHeard = heard
        lastResult = result
        onDisplayChanged()
    }

    override fun setPausedReason(reason: String?) {
        pausedReason = reason
        onDisplayChanged()
    }

    /** 設定頁預覽：顯示某個狀態（結果類會停 [holdMs] 毫秒，方便看長結果怎麼捲）。 */
    fun demo(state: BubbleState, heard: String = "", result: String = "", level: Float = 0f, holdMs: Long = 6_000L) {
        if (heard.isNotEmpty() || result.isNotEmpty()) { lastHeard = heard; lastResult = result }
        this.level = level
        if (state == BubbleState.LISTENING || state == BubbleState.HEARING || state == BubbleState.THINKING || state == BubbleState.PAUSED) {
            flashState = null
            handler.removeCallbacks(endFlashRunnable)
        }
        setState(state)
        if (flashState != null) {
            flashHoldMs = holdMs
            rescheduleFlashEnd()
        }
    }

    /** 螢幕旋轉、鏡頭孔資訊改變、微調偏移改了之後呼叫：重新算位置與大小。 */
    fun relayout() {
        val v = capsuleView ?: return
        val lp = capsuleLp ?: return
        val w = wm ?: return
        hideCard()
        val f = computeFrame(w)
        frame = f
        v.syncFrame()
        v.applyTextSize()
        lp.height = f.height
        lp.y = f.top
        widthAnim?.removeAllListeners(); widthAnim?.cancel(); widthAnim = null
        measureTarget().let { (w, sh) -> targetW = w; targetShift = sh }
        curW = targetW; curShift = targetShift
        applyWindowWidth(curW, curShift)
        v.invalidate()
    }

    private fun relayoutKeepCard() = relayout()

    // ───────────────────────── 視窗 ─────────────────────────

    private fun tryAdd(c: Context, type: Int): Boolean {
        val w = c.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
        wm = w; winCtx = c; winType = type
        val f = computeFrame(w)
        frame = f
        val view = CapsuleView(c)
        measureTarget().let { (w, sh) -> targetW = w; targetShift = sh }
        curW = targetW; curShift = targetShift
        curBg = bgColor(displayState)
        curBorder = borderColor(displayState)
        val winW = windowWidthFor(curW)
        val lp = WindowManager.LayoutParams(
            winW, f.height, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = CapsuleGeometry.windowX(f.centerX + curShift, winW, screenW)
            y = f.top
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            title = "VoiceHubCommandCapsule"
        }
        val ok = runCatching { w.addView(view, lp) }.isSuccess
        if (!ok) {
            wm = null; winCtx = ctx
            return false
        }
        capsuleView = view
        capsuleLp = lp
        view.syncFrame()
        return true
    }

    private fun computeFrame(w: WindowManager): CapsuleGeometry.Frame {
        style = CapsuleStyle.load(prefs)
        val metrics = w.currentWindowMetrics
        val insets = metrics.windowInsets
        screenW = metrics.bounds.width()
        val statusH = insets.getInsets(WindowInsets.Type.statusBars()).top.takeIf { it > 0 } ?: dp(24f).roundToInt()
        val cut = insets.displayCutout
        // Android 12 起有鏡頭孔的實際形狀，比 boundingRects（常從螢幕頂端算起）準
        val pathBox = if (android.os.Build.VERSION.SDK_INT >= 31) cut?.cutoutPath?.let { path ->
            val r = android.graphics.RectF(); path.computeBounds(r, true)
            CapsuleGeometry.Box(r.left.roundToInt(), r.top.roundToInt(), r.right.roundToInt(), r.bottom.roundToInt()).takeIf { it.width > 0 && it.height > 0 }
        } else null
        val raw = cut?.boundingRects.orEmpty().map { CapsuleGeometry.Box(it.left, it.top, it.right, it.bottom) }
        val rects = if (pathBox != null && raw.size <= 1) listOf(pathBox) else raw.map { CapsuleGeometry.normalizeHole(it) }
        if (!holeLogged) {
            holeLogged = true
            tw.hoonsor.log.HLog.i("指令膠囊", "螢幕寬 $screenW、狀態列 $statusH、密度 $density；鏡頭孔 rects=$raw、形狀=$pathBox → 採用 $rects")
        }
        // 只把「靠近水平中央的小孔」當鏡頭孔（Reno 14F 是正中間的打孔）；角落或很大的瀏海（模擬器的 hole 模擬是左上角 136px）
        // 照著包會跑出螢幕或變很高，這時改用「螢幕中央、狀態列中線」
        val small = dp(60f)
        val hole = CapsuleGeometry.pickHole(
            rects.filter { it.width <= small && it.height <= small && abs(it.centerX - screenW / 2f) <= screenW * 0.2f },
            screenW, max(statusH, dp(48f).roundToInt()),
        )
        val holeGapPad = dp(4f).roundToInt()
        autoGapDp = hole?.let { ((it.width + 2 * holeGapPad) / density).roundToInt() } ?: 0
        return CapsuleGeometry.frame(
            screenW = screenW,
            statusH = statusH,
            hole = hole,
            dx = dp(style.dx.toFloat()).roundToInt(),
            dy = dp(style.dy.toFloat()).roundToInt(),
            minH = dp(MIN_H_DP).roundToInt(),
            holePadV = dp(6f).roundToInt(),
            holeGapPad = holeGapPad,
            belowStatusBar = winType != WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            height = if (style.heightDp > 0) dp(style.heightDp.toFloat()).roundToInt() else 0,
            gapOverride = if (style.gapDp >= 0) dp(style.gapDp.toFloat()).roundToInt() else -1,
        )
    }

    private var holeLogged = false

    private fun windowWidthFor(w: Float): Int = (ceil(w).toInt() + 2).coerceAtMost(max(1, screenW))

    /**
     * 觸控穿透的做法：視窗本身只跟膠囊一樣寬（不是整個螢幕寬）。
     * 理由：同一個視窗內，View 的 onTouchEvent 回 false 並不會把觸控交給後面的其他 APP 視窗
     * （觸控是以視窗為單位分派的），只有落在視窗外的觸控才會因 FLAG_NOT_TOUCH_MODAL 傳給後面。
     * 所以寬度動畫開始時把視窗設成 max(目前寬, 目標寬)，結束時再縮成目標寬；一次轉換只更新兩次視窗，不是每幀更新。
     */
    private fun applyWindowWidth(w: Float, shift: Float) {
        val v = capsuleView ?: return
        val lp = capsuleLp ?: return
        val f = frame ?: return
        val winW = windowWidthFor(w)
        lp.width = winW
        lp.x = CapsuleGeometry.windowX(f.centerX + shift, winW, screenW)
        runCatching { wm?.updateViewLayout(v, lp) }
        v.invalidate()
    }

    // ───────────────────────── 狀態 → 外觀 ─────────────────────────

    /** 長結果要捲完才收：依目前的 [rightOverflow] 重新排結束時間 */
    private fun rescheduleFlashEnd() {
        if (flashState == null) return
        val total = CapsuleGeometry.resultDuration(rightOverflow, flashHoldMs, MARQUEE_DELAY_MS, dp(MARQUEE_DP_PER_SEC), MARQUEE_HOLD_MS)
        val left = (flashStartMs + total - SystemClock.uptimeMillis()).coerceAtLeast(0L)
        handler.removeCallbacks(endFlashRunnable)
        handler.postDelayed(endFlashRunnable, left)
    }

    private fun onDisplayChanged() {
        if (cardView != null) updateCardText()
        val v = capsuleView ?: return
        val (newW, newShift) = measureTarget()
        rescheduleFlashEnd()
        val newBg = bgColor(displayState)
        val newBorder = borderColor(displayState)
        if (abs(newW - targetW) < 0.5f && abs(newW - curW) < 0.5f && abs(newShift - curShift) < 0.5f && newBg == curBg && newBorder == curBorder) {
            v.invalidate()
            return
        }
        widthAnim?.removeAllListeners(); widthAnim?.cancel()
        val fromW = curW
        val fromShift = curShift
        val fromBg = curBg
        val fromBorder = curBorder
        targetW = newW
        targetShift = newShift
        // 動畫期間視窗要蓋住前後兩個膠囊的範圍
        val lo = min(fromShift - fromW / 2f, newShift - newW / 2f)
        val hi = max(fromShift + fromW / 2f, newShift + newW / 2f)
        applyWindowWidth(hi - lo, (lo + hi) / 2f)
        widthAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = WIDTH_ANIM_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val k = it.animatedValue as Float
                curW = fromW + (newW - fromW) * k
                curShift = fromShift + (newShift - fromShift) * k
                curBg = blend(fromBg, newBg, k)
                curBorder = blend(fromBorder, newBorder, k)
                capsuleView?.invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    curW = newW; curShift = newShift; curBg = newBg; curBorder = newBorder
                    applyWindowWidth(newW, newShift)
                }
            })
            start()
        }
    }

    private fun bgColor(s: BubbleState): Int = when (s) {
        // 在聽：底色透明，露出底下的極光（倬 2026-12-12：跟對話畫面一樣）；結果色是不透明的，會蓋住極光
        BubbleState.LISTENING, BubbleState.HEARING -> Color.TRANSPARENT
        BubbleState.PAUSED -> Color.BLACK
        BubbleState.THINKING -> hsl(258f, 0.40f, 0.30f)
        BubbleState.SUCCESS -> hsl(150f, 0.59f, 0.30f)
        BubbleState.NOT_COMMAND -> hsl(36f, 0.77f, 0.30f)
        BubbleState.FAILED -> hsl(3f, 0.58f, 0.40f)
        BubbleState.BLOCKED -> hsl(43f, 0.50f, 0.24f)
    }

    private fun borderColor(s: BubbleState): Int = when (s) {
        BubbleState.LISTENING, BubbleState.HEARING -> Color.argb(56, 255, 255, 255)
        BubbleState.PAUSED -> BORDER_DARK
        BubbleState.THINKING -> hsl(258f, 0.40f, 0.40f)
        BubbleState.SUCCESS -> hsl(150f, 0.50f, 0.40f)
        BubbleState.NOT_COMMAND -> hsl(36f, 0.65f, 0.42f)
        BubbleState.FAILED -> hsl(3f, 0.55f, 0.52f)
        BubbleState.BLOCKED -> hsl(43f, 0.45f, 0.36f)
    }

    private fun leftLabel(s: BubbleState): String? = when (s) {
        BubbleState.THINKING -> "辨識中"
        BubbleState.SUCCESS -> "完成"
        BubbleState.NOT_COMMAND -> "不是指令"
        BubbleState.FAILED -> "失敗"
        BubbleState.BLOCKED -> "沒執行"
        BubbleState.PAUSED -> "暫停"
        else -> null
    }

    /** 右邊的文字；null＝右邊畫圖（麥克風或音量條） */
    private fun rightText(s: BubbleState): String? = when (s) {
        BubbleState.LISTENING, BubbleState.HEARING -> null
        BubbleState.THINKING -> "…"
        BubbleState.SUCCESS -> CapsuleGeometry.successText(lastHeard, lastResult)
        BubbleState.NOT_COMMAND -> lastHeard.orEmpty().trim()
        BubbleState.FAILED -> CapsuleGeometry.stripPrefix(lastResult, "失敗：")
        BubbleState.BLOCKED -> CapsuleGeometry.stripPrefix(lastResult, "沒執行：")
        BubbleState.PAUSED -> CapsuleGeometry.pausedLabel(pausedReason)
    }

    // 尺寸（跟高度連動）
    private val capH: Float get() = (frame?.height ?: dp(MIN_H_DP).roundToInt()).toFloat()
    private val iconSize: Float get() = (capH * 0.46f).coerceIn(dp(9f), dp(16f))
    private val padOuter: Float get() = max(dp(7f), capH * 0.30f)
    private fun textPx(): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, style.textSp, winCtx.resources.displayMetrics)
    private val padInner: Float get() = dp(5f)
    private val labelGap: Float get() = dp(4f)
    private val barsWidth: Float get() = 4 * dp(2.5f) + 3 * dp(2.5f)

    private val measurePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD }

    /** （總寬, 中心偏移） */
    private fun measureTarget(): Pair<Float, Float> {
        val s = displayState
        measurePaint.textSize = textPx()
        val leftIcon = if (s == BubbleState.LISTENING) dp(7f) else iconSize
        // 文字多留 2dp：剛好等寬時 TextUtils.ellipsize 會因小數誤差把字截成「完…」（v0.35.2 模擬器實測）
        val slack = dp(2f)
        val left = leftIcon + (leftLabel(s)?.let { labelGap + measurePaint.measureText(it) + slack } ?: 0f)
        val right = when (s) {
            BubbleState.LISTENING -> iconSize
            BubbleState.HEARING -> barsWidth
            else -> rightText(s).orEmpty().let { if (it.isEmpty()) 0f else measurePaint.measureText(it) + slack }
        }
        val sw = if (screenW > 0) screenW else winCtx.resources.displayMetrics.widthPixels
        // 兩側至少留 14dp（倬 2026-12-14：長結果時膠囊跑出畫面；曲面邊緣也會吃掉一點）
        val margin = dp(EDGE_MARGIN_DP)
        val maxW = if (style.maxWidthDp > 0) min(dp(style.maxWidthDp.toFloat()), sw - 2 * margin) else sw - 2 * margin
        val minW = min(dp(style.minWidthDp.toFloat()), maxW)
        val gap = frame?.gap ?: 0
        val cx = frame?.centerX ?: (sw / 2f)
        val (l, r) = CapsuleGeometry.sides(
            gap, left, right, padOuter, padInner, minW, maxW,
            maxLeft = (cx - gap / 2f - margin).coerceAtLeast(0f),
            maxRight = (sw - cx - gap / 2f - margin).coerceAtLeast(0f),
        )
        rightOverflow = if (rightText(s).isNullOrEmpty()) 0f else (right - (r - padOuter - padInner)).coerceAtLeast(0f)
        return (gap + l + r) to (r - l) / 2f
    }

    // ───────────────────────── 卡片 ─────────────────────────

    private fun toggleCard() {
        if (cardView != null) hideCard() else showCard()
    }

    private fun makeText(sizeSp: Float, color: Int, bold: Boolean = false) = TextView(winCtx).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun showCard() {
        val w = wm ?: return
        val f = frame ?: return
        hideCard()
        val card = object : LinearLayout(winCtx) {
            // 卡片上有任何觸控就重新計時（「5 秒沒動作就收起」）
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                handler.removeCallbacks(hideCardRunnable)
                handler.postDelayed(hideCardRunnable, CARD_MS)
                return super.dispatchTouchEvent(ev)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            val p = dp(12f).roundToInt()
            setPadding(p, dp(10f).roundToInt(), p, dp(10f).roundToInt())
            background = GradientDrawable().apply {
                cornerRadius = dp(14f)
                setColor(hsl(220f, 0.15f, 0.14f, 0.94f))
                setStroke(dp(1f).roundToInt(), hsl(220f, 0.12f, 0.30f, 0.9f))
            }
        }
        val maxTextW = (screenW * MAX_WIDTH_RATIO - dp(24f)).roundToInt().coerceAtLeast(dp(120f).roundToInt())
        cardHeard = makeText(14f, hsl(210f, 0.20f, 0.92f), bold = true).also { it.maxWidth = maxTextW }
        cardResult = makeText(13f, hsl(210f, 0.15f, 0.78f)).also { it.maxWidth = maxTextW }
        cardReason = makeText(12f, hsl(38f, 0.60f, 0.70f)).also { it.maxWidth = maxTextW }
        val closeBtn = TextView(winCtx).apply {
            text = "關閉指令模式"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(hsl(3f, 0.70f, 0.85f))
            gravity = Gravity.CENTER
            val ph = dp(14f).roundToInt()
            val pv = dp(7f).roundToInt()
            setPadding(ph, pv, ph, pv)
            background = GradientDrawable().apply {
                cornerRadius = dp(10f)
                setColor(hsl(3f, 0.45f, 0.26f, 0.95f))
            }
            isClickable = true
            setOnClickListener {
                hideCard()
                onClose()
            }
        }
        card.addView(cardHeard)
        card.addView(cardResult)
        card.addView(cardReason)
        card.addView(
            closeBtn,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8f).roundToInt()
            },
        )
        cardView = card
        updateCardText()

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            winType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            // CENTER_HORIZONTAL 時 x 是相對螢幕中央的偏移
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = (f.centerX - screenW / 2f).roundToInt()
            y = f.top + f.height + dp(6f).roundToInt()
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            title = "VoiceHubCommandCapsuleCard"
        }
        if (runCatching { w.addView(card, lp) }.isFailure) {
            cardView = null
            return
        }
        handler.removeCallbacks(hideCardRunnable)
        handler.postDelayed(hideCardRunnable, CARD_MS)
    }

    private fun hideCard() {
        handler.removeCallbacks(hideCardRunnable)
        cardView?.let { v -> runCatching { wm?.removeView(v) } }
        cardView = null
        cardHeard = null
        cardResult = null
        cardReason = null
    }

    private fun updateCardText() {
        val heard = lastHeard
        if (heard.isNullOrBlank()) {
            cardHeard?.text = "還沒聽到指令"
            cardResult?.visibility = View.GONE
        } else {
            cardHeard?.text = "聽到：$heard"
            cardResult?.text = "結果：${lastResult.orEmpty()}"
            cardResult?.visibility = View.VISIBLE
        }
        val reason = pausedReason
        if (baseState == BubbleState.PAUSED && !reason.isNullOrBlank()) {
            cardReason?.text = reason
            cardReason?.visibility = View.VISIBLE
        } else if (baseState == BubbleState.PAUSED) {
            cardReason?.text = "暫停中"
            cardReason?.visibility = View.VISIBLE
        } else {
            cardReason?.visibility = View.GONE
        }
    }

    // ───────────────────────── 膠囊 View ─────────────────────────

    @SuppressLint("ViewConstructor")
    private inner class CapsuleView(context: Context) : View(context) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(1f)
        }
        private val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val iconFill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            textSize = textPx()
        }

        fun applyTextSize() { text.textSize = textPx(); invalidate() }
        private val aurora = Paint(Paint.ANTI_ALIAS_FLAG)
        private val auroraMatrix = Matrix()
        private var auroraShader: LinearGradient? = null
        private var auroraSpan = 0f
        private val pill = RectF()
        private val tmp = RectF()
        private val clip = Path()
        private val path = Path()
        private val tick = Runnable { invalidate() }
        private var marqueeRunning = false
        // 拖曳（設定頁打開「拖曳調整位置」時）
        private var downRawX = 0f
        private var downRawY = 0f
        private var downDx = 0
        private var downDy = 0
        private var dragging = false

        fun syncFrame() = invalidate()

        override fun onDraw(canvas: Canvas) {
            val f = frame ?: return
            val now = SystemClock.uptimeMillis()
            val s = displayState
            marqueeRunning = false
            val h = height.toFloat().takeIf { it > 0f } ?: f.height.toFloat()
            // 膠囊中心在視窗內的 x（視窗可能被夾在螢幕邊而不完全置中）
            val lp = capsuleLp
            val cx = if (lp != null) f.centerX - lp.x else width / 2f
            val cy = h / 2f
            val r = h / 2f
            pill.set(cx + curShift - curW / 2f, 0f, cx + curShift + curW / 2f, h)

            // 極光底（對話畫面的四色，調暗讓白字看得清楚），緩慢往右流動；結果色不透明時會被蓋掉
            if (s == BubbleState.LISTENING || s == BubbleState.HEARING || Color.alpha(curBg) < 255) {
                val span = max(pill.width(), dp(120f)) * 2f
                val phase = (now % AURORA_MS).toFloat() / AURORA_MS
                auroraMatrix.setTranslate(pill.left - span * phase, 0f)
                if (auroraShader == null || auroraSpan != span) {
                    auroraSpan = span
                    auroraShader = LinearGradient(0f, 0f, span, 0f, AURORA, null, Shader.TileMode.MIRROR)
                }
                auroraShader!!.setLocalMatrix(auroraMatrix)
                aurora.shader = auroraShader
                canvas.drawRoundRect(pill, r, r, aurora)
            }
            // 底與邊框
            fill.color = curBg
            canvas.drawRoundRect(pill, r, r, fill)
            stroke.color = curBorder
            tmp.set(pill); tmp.inset(stroke.strokeWidth / 2f, stroke.strokeWidth / 2f)
            canvas.drawRoundRect(tmp, r, r, stroke)

            // 成功：開頭 260ms 疊一層淡白閃一下
            val sinceFlash = now - flashStartMs
            val successFlash = s == BubbleState.SUCCESS && sinceFlash in 0 until SUCCESS_FLASH_MS
            if (successFlash) {
                fill.color = Color.argb((150 * (1f - sinceFlash / SUCCESS_FLASH_MS.toFloat())).toInt().coerceIn(0, 255), 255, 255, 255)
                canvas.drawRoundRect(pill, r, r, fill)
            }

            canvas.save()
            clip.reset()
            clip.addRoundRect(pill, r, r, Path.Direction.CW)
            canvas.clipPath(clip)

            val fg = if (s == BubbleState.PAUSED) PAUSED_TEXT else TEXT_LIGHT
            text.color = fg
            icon.color = fg
            iconFill.color = fg
            icon.strokeWidth = dp(1.6f)
            val gap = f.gap
            val leftStart = pill.left + padOuter
            val leftEnd = cx - gap / 2f - padInner
            val rightStart = cx + gap / 2f + padInner
            val rightEnd = pill.right - padOuter
            val sz = iconSize

            // 左側：圖示＋短字（貼外側）
            var x = leftStart
            when (s) {
                BubbleState.LISTENING -> {
                    val phase = (now % BREATH_MS).toFloat() / BREATH_MS
                    val a = 0.35f + 0.65f * (0.5f + 0.5f * sin((phase * 2 * PI).toFloat()))
                    iconFill.color = Color.argb((255 * a).roundToInt(), 235, 240, 250)
                    val rr = dp(3.5f)
                    canvas.drawCircle(x + rr, cy, rr, iconFill)
                    x += rr * 2
                }
                BubbleState.HEARING -> { drawMic(canvas, x + sz / 2f, cy, sz); x += sz }
                BubbleState.THINKING -> { drawSpinner(canvas, x + sz / 2f, cy, sz, now); x += sz }
                BubbleState.SUCCESS -> { drawCheck(canvas, x + sz / 2f, cy, sz); x += sz }
                BubbleState.NOT_COMMAND -> { drawQuestion(canvas, x + sz / 2f, cy, sz); x += sz }
                BubbleState.FAILED -> { drawCross(canvas, x + sz / 2f, cy, sz); x += sz }
                BubbleState.BLOCKED -> { drawLock(canvas, x + sz / 2f, cy, sz); x += sz }
                BubbleState.PAUSED -> { drawPause(canvas, x + sz / 2f, cy, sz); x += sz }
            }
            leftLabel(s)?.let { label ->
                x += labelGap
                drawTextLeft(canvas, label, x, max(x, leftEnd), cy)
            }

            // 右側：麥克風／音量條／文字（貼外側）
            when (s) {
                BubbleState.LISTENING -> drawMic(canvas, rightEnd - sz / 2f, cy, sz)
                BubbleState.HEARING -> {
                    smoothLevel += (level - smoothLevel) * 0.25f
                    drawBars(canvas, rightEnd - barsWidth, cy, h, now)
                }
                else -> rightText(s)?.takeIf { it.isNotEmpty() }?.let { drawTextRight(canvas, it, rightStart, rightEnd, cy, now) }
            }
            canvas.restore()

            // 下一幀：只在有動畫時排，靜止狀態不空轉
            removeCallbacks(tick)
            val animating = widthAnim?.isRunning == true
            when {
                successFlash || marqueeRunning || s == BubbleState.THINKING || s == BubbleState.HEARING || animating -> postInvalidateOnAnimation()
                s == BubbleState.LISTENING -> postDelayed(tick, BREATH_FRAME_MS)
                else -> Unit
            }
        }

        private fun drawTextLeft(c: Canvas, str: String, left: Float, right: Float, cy: Float) {
            val avail = (right - left).coerceAtLeast(0f)
            if (avail <= 0f) return
            val t = TextUtils.ellipsize(str, text, avail, TextUtils.TruncateAt.END).toString()
            c.drawText(t, left, cy - (text.descent() + text.ascent()) / 2f, text)
        }

        /** 放得下就靠右；放不下就在這一段裡慢慢往左捲，捲到底停住（v0.38.1，原本是截成「…」） */
        private fun drawTextRight(c: Canvas, str: String, left: Float, right: Float, cy: Float, now: Long) {
            val avail = (right - left).coerceAtLeast(0f)
            if (avail <= 0f) return
            val w = text.measureText(str)
            val baseY = cy - (text.descent() + text.ascent()) / 2f
            if (w <= avail + 0.5f) {
                c.drawText(str, right - w, baseY, text)
                return
            }
            val off = CapsuleGeometry.marqueeOffset(w - avail, now - flashStartMs, MARQUEE_DELAY_MS, dp(MARQUEE_DP_PER_SEC))
            c.save()
            c.clipRect(left, 0f, right, height.toFloat())
            c.drawText(str, left - off, baseY, text)
            c.restore()
            if (off < w - avail) marqueeRunning = true
        }

        /** 麥克風：圓角膠囊頭＋U 形托架＋支桿 */
        private fun drawMic(c: Canvas, cx: Float, cy: Float, s: Float) {
            val u = s / 16f
            icon.strokeWidth = max(dp(1.3f), 1.6f * u)
            tmp.set(cx - 3f * u, cy - 7.5f * u, cx + 3f * u, cy + 2.5f * u)
            c.drawRoundRect(tmp, 3f * u, 3f * u, icon)
            tmp.set(cx - 6f * u, cy - 4f * u, cx + 6f * u, cy + 5f * u)
            c.drawArc(tmp, 0f, 180f, false, icon)
            c.drawLine(cx, cy + 5f * u, cx, cy + 7.5f * u, icon)
        }

        private fun drawBars(c: Canvas, left: Float, cy: Float, h: Float, now: Long) {
            val bw = dp(2.5f)
            val gap = dp(2.5f)
            val minH = dp(3f)
            val maxH = h * 0.56f
            iconFill.color = hsl(195f, 0.55f, 0.72f)
            for (i in 0 until 4) {
                val wobble = 0.12f * sin((now / 140f + i * 1.7f).toDouble()).toFloat()
                val k = (smoothLevel * BAR_FACTORS[i] * 1.5f + wobble * smoothLevel).coerceIn(0f, 1f)
                val bh = minH + (maxH - minH) * k
                val x = left + i * (bw + gap)
                tmp.set(x, cy - bh / 2f, x + bw, cy + bh / 2f)
                c.drawRoundRect(tmp, bw / 2f, bw / 2f, iconFill)
            }
        }

        private fun drawSpinner(c: Canvas, cx: Float, cy: Float, s: Float, now: Long) {
            val rr = s * 0.38f
            tmp.set(cx - rr, cy - rr, cx + rr, cy + rr)
            icon.strokeWidth = dp(1.8f)
            val start = (now % 900L) * 360f / 900f
            c.drawArc(tmp, start, 260f, false, icon)
        }

        private fun drawCheck(c: Canvas, cx: Float, cy: Float, s: Float) {
            val k = s * 0.34f
            icon.strokeWidth = dp(2f)
            path.reset()
            path.moveTo(cx - k, cy)
            path.lineTo(cx - k * 0.25f, cy + k * 0.75f)
            path.lineTo(cx + k * 1.05f, cy - k * 0.8f)
            c.drawPath(path, icon)
        }

        private fun drawCross(c: Canvas, cx: Float, cy: Float, s: Float) {
            val k = s * 0.28f
            icon.strokeWidth = dp(2f)
            c.drawLine(cx - k, cy - k, cx + k, cy + k, icon)
            c.drawLine(cx + k, cy - k, cx - k, cy + k, icon)
        }

        private fun drawQuestion(c: Canvas, cx: Float, cy: Float, s: Float) {
            val k = s * 0.22f
            icon.strokeWidth = dp(1.8f)
            tmp.set(cx - k, cy - k * 2.2f, cx + k, cy - k * 0.2f)
            path.reset()
            path.addArc(tmp, 180f, 270f)   // 上半圓＋右側往下
            path.lineTo(cx, cy + k * 0.6f)  // 往下到中間
            c.drawPath(path, icon)
            c.drawCircle(cx, cy + k * 1.7f, dp(1.2f), iconFill)
        }

        private fun drawLock(c: Canvas, cx: Float, cy: Float, s: Float) {
            val bw = s * 0.62f
            val bh = s * 0.44f
            icon.strokeWidth = dp(1.6f)
            tmp.set(cx - bw / 2f, cy - bh * 0.1f, cx + bw / 2f, cy + bh * 0.9f)
            c.drawRoundRect(tmp, dp(1.5f), dp(1.5f), iconFill)
            val sr = bw * 0.32f
            tmp.set(cx - sr, cy - bh * 0.1f - sr * 1.9f, cx + sr, cy - bh * 0.1f + sr * 0.1f)
            c.drawArc(tmp, 180f, 180f, false, icon)
            c.drawLine(cx - sr, cy - bh * 0.1f - sr * 0.9f, cx - sr, cy - bh * 0.1f, icon)
            c.drawLine(cx + sr, cy - bh * 0.1f - sr * 0.9f, cx + sr, cy - bh * 0.1f, icon)
        }

        private fun drawPause(c: Canvas, cx: Float, cy: Float, s: Float) {
            val hh = s * 0.28f
            val g = s * 0.14f
            icon.strokeWidth = dp(2.2f)
            c.drawLine(cx - g, cy - hh, cx - g, cy + hh, icon)
            c.drawLine(cx + g, cy - hh, cx + g, cy + hh, icon)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            // 視窗已縮到膠囊寬；寬度動畫中視窗可能比膠囊寬一點，那一小段不接
            val inside = e.x >= pill.left && e.x <= pill.right
            if (style.drag) return dragTouch(e, inside)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> return inside
                MotionEvent.ACTION_UP -> {
                    if (inside) performClick()
                    return true
                }
            }
            return inside
        }

        /** 拖曳模式：手指拖到哪膠囊跟到哪，放開時存成新的左右／上下偏移（dp） */
        private fun dragTouch(e: MotionEvent, inside: Boolean): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (!inside) return false
                    downRawX = e.rawX; downRawY = e.rawY
                    downDx = style.dx; downDy = style.dy
                    dragging = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val mx = e.rawX - downRawX
                    val my = e.rawY - downRawY
                    if (!dragging && abs(mx) + abs(my) < dp(4f)) return true
                    dragging = true
                    val nx = (downDx + mx / density).roundToInt().coerceIn(CapsuleStyle.DX_RANGE)
                    val ny = (downDy + my / density).roundToInt().coerceIn(CapsuleStyle.DY_RANGE)
                    if (nx != style.dx || ny != style.dy) {
                        style.copy(dx = nx, dy = ny).save(prefs)
                        relayoutKeepCard()
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragging && inside) performClick()
                    dragging = false
                    return true
                }
                MotionEvent.ACTION_CANCEL -> { dragging = false; return true }
            }
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            toggleCard()
            return true
        }

        override fun onConfigurationChanged(newConfig: Configuration?) {
            super.onConfigurationChanged(newConfig)
            // 轉向後螢幕尺寸與鏡頭孔位置都會變：等新的 insets 生效再重算
            post { relayout() }
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(tick)
            super.onDetachedFromWindow()
        }
    }

    companion object {
        private const val MIN_H_DP = 22f
        private const val MAX_WIDTH_RATIO = 0.75f
        private const val EDGE_MARGIN_DP = 14f
        /** 長結果：先停 0.8 秒再捲，每秒 45dp，捲完停 1.5 秒 */
        private const val MARQUEE_DELAY_MS = 800L
        private const val MARQUEE_DP_PER_SEC = 45f
        private const val MARQUEE_HOLD_MS = 1_500L
        /** 最近一次算出的「自動」中間留空（dp），設定頁滑桿的起始值用 */
        @Volatile var autoGapDp = 0
        private const val WIDTH_ANIM_MS = 220L
        /** 結果（成功、不是指令、失敗、沒執行）顯示多久再回到持續狀態 */
        private const val RESULT_MS = 2_500L
        private const val SUCCESS_FLASH_MS = 260L
        private const val CARD_MS = 5_000L
        private const val BREATH_MS = 2_400L
        /** 極光流完一輪的時間 */
        private const val AURORA_MS = 9_000L
        /** 對話畫面極光四色（Theme.kt C.aurora*）同色相，亮度壓到 0.34～0.40 讓白字清楚 */
        private val AURORA = intArrayOf(
            hsl(222f, 0.75f, 0.38f), hsl(268f, 0.62f, 0.40f), hsl(328f, 0.58f, 0.37f), hsl(172f, 0.60f, 0.30f), hsl(222f, 0.75f, 0.38f),
        )
        /** 待命呼吸點的更新間隔：20 fps 就夠順，省電 */
        private const val BREATH_FRAME_MS = 50L
        private val BAR_FACTORS = floatArrayOf(0.65f, 1f, 0.85f, 0.55f)

        private val BORDER_DARK = Color.rgb(0x2A, 0x2E, 0x38)
        private val PAUSED_TEXT = Color.rgb(0x8A, 0x8F, 0x9C)
        private val TEXT_LIGHT = hsl(210f, 0.20f, 0.93f)

        private fun blend(a: Int, b: Int, k: Float): Int {
            fun ch(x: Int, y: Int) = (x + (y - x) * k).roundToInt().coerceIn(0, 255)
            return Color.argb(
                ch(Color.alpha(a), Color.alpha(b)), ch(Color.red(a), Color.red(b)),
                ch(Color.green(a), Color.green(b)), ch(Color.blue(a), Color.blue(b)),
            )
        }
    }
}
