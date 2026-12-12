package tw.hoonsor.voicehub.command

import android.animation.TimeAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** 指令模式圓點的狀態。SUCCESS／FAILED／BLOCKED 是一次性閃爍，其餘是持續狀態。 */
/** NOT_COMMAND：聽到的話不是指令（指令不存在），v0.34.0 新增 */
enum class BubbleState { LISTENING, HEARING, THINKING, SUCCESS, NOT_COMMAND, FAILED, BLOCKED, PAUSED }

/**
 * 指令模式的浮動小圓點（TYPE_APPLICATION_OVERLAY）。
 *
 * - 可拖動；放手貼齊左右邊緣；拖到底部「✕ 關閉」圈放手 → 呼叫 [onClose]。
 * - 點一下展開小卡片顯示最後一句聽到的文字與結果，再點一下或 4 秒後收起。
 * - 所有方法都必須在主執行緒呼叫。
 */
class CommandBubble(private val ctx: Context, private val onClose: () -> Unit) : CommandIndicator {

    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val prefs = ctx.getSharedPreferences("command_bubble", Context.MODE_PRIVATE)
    private val density = ctx.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())

    private fun dp(v: Float): Int = (v * density).roundToInt()

    // 尺寸：圓點 44dp，視窗 60dp（外圈放大與呼吸需要一點空間）
    private val dotSizePx = dp(44f)
    private val winSizePx = dp(60f)
    private val edgeMarginPx = dp(4f)
    /** 視窗邊緣到圓點邊緣的距離 */
    private val insetPx = (winSizePx - dotSizePx) / 2

    // 狀態
    private var baseState = BubbleState.LISTENING      // 持續狀態
    private var flashState: BubbleState? = null        // 一次性閃爍中的狀態
    private var flashStartMs = 0L
    private var level = 0f
    private var smoothLevel = 0f
    private var lastHeard: String? = null
    private var lastResult: String? = null
    private var pausedReason: String? = null

    // 視窗
    private var bubbleView: BubbleView? = null
    private var bubbleLp: WindowManager.LayoutParams? = null
    private var closeView: CloseTargetView? = null
    private var cardView: LinearLayout? = null
    private var cardHeard: TextView? = null
    private var cardResult: TextView? = null
    private var cardReason: TextView? = null

    private var ticker: TimeAnimator? = null
    private var snapAnimator: ValueAnimator? = null
    private val hideCardRunnable = Runnable { hideCard() }

    val isShowing: Boolean get() = bubbleView != null

    // ───────────────────────── 公開介面 ─────────────────────────

    override fun show() {
        if (bubbleView != null) return
        val view = BubbleView(ctx)
        val (sw, sh) = screenSize()
        val defX = sw - winSizePx + insetPx - edgeMarginPx
        val defY = sh / 3 - winSizePx / 2
        val lp = baseLp(winSizePx, winSizePx).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("x", defX)
            y = prefs.getInt("y", defY)
        }
        clampInto(lp)
        val ok = runCatching { wm.addView(view, lp) }.isSuccess
        if (!ok) return  // 沒有上層權限或其他錯誤：安靜放棄
        bubbleView = view
        bubbleLp = lp
        startTicker()
    }

    override fun hide() {
        ticker?.cancel(); ticker = null
        snapAnimator?.cancel(); snapAnimator = null
        handler.removeCallbacksAndMessages(null)
        hideCard()
        hideCloseTarget()
        bubbleView?.let { v -> runCatching { wm.removeView(v) } }
        bubbleView = null
        bubbleLp = null
    }

    override fun setState(state: BubbleState) {
        when (state) {
            BubbleState.SUCCESS, BubbleState.NOT_COMMAND, BubbleState.FAILED, BubbleState.BLOCKED -> {
                flashState = state
                flashStartMs = SystemClock.uptimeMillis()
            }
            else -> baseState = state  // 閃爍中收到持續狀態：只更新閃完要回去的狀態
        }
        if (cardView != null) updateCardText()
        bubbleView?.invalidate()
    }

    override fun setLevel(level: Float) {
        this.level = level.coerceIn(0f, 1f)
    }

    override fun setLast(heard: String, result: String) {
        lastHeard = heard
        lastResult = result
        if (cardView != null) updateCardText()
    }

    override fun setPausedReason(reason: String?) {
        pausedReason = reason
        if (cardView != null) updateCardText()
    }

    // ───────────────────────── 視窗工具 ─────────────────────────

    private fun baseLp(w: Int, h: Int, touchable: Boolean = true) = WindowManager.LayoutParams(
        w, h,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
        PixelFormat.TRANSLUCENT,
    )

    private fun screenSize(): Pair<Int, Int> {
        val b = wm.currentWindowMetrics.bounds
        return b.width() to b.height()
    }

    /** 把圓點位置夾在螢幕範圍內（圓點本體不出界，留 4dp）。 */
    private fun clampInto(lp: WindowManager.LayoutParams) {
        val (sw, sh) = screenSize()
        val minX = edgeMarginPx - insetPx
        val maxX = sw - winSizePx + insetPx - edgeMarginPx
        val minY = edgeMarginPx - insetPx
        val maxY = sh - winSizePx + insetPx - edgeMarginPx
        lp.x = lp.x.coerceIn(minX, max(minX, maxX))
        lp.y = lp.y.coerceIn(minY, max(minY, maxY))
    }

    private fun updateBubbleLayout() {
        val v = bubbleView ?: return
        val lp = bubbleLp ?: return
        runCatching { wm.updateViewLayout(v, lp) }
    }

    private fun savePosition() {
        val lp = bubbleLp ?: return
        prefs.edit().putInt("x", lp.x).putInt("y", lp.y).apply()
    }

    private fun isOnRightSide(): Boolean {
        val lp = bubbleLp ?: return true
        return lp.x + winSizePx / 2 > screenSize().first / 2
    }

    /** 放手後貼齊最近的左／右邊緣。 */
    private fun snapToEdge() {
        val lp = bubbleLp ?: return
        clampInto(lp)
        val (sw, _) = screenSize()
        val targetX = if (isOnRightSide()) sw - winSizePx + insetPx - edgeMarginPx
        else edgeMarginPx - insetPx
        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofInt(lp.x, targetX).apply {
            duration = 220
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val cur = bubbleLp ?: return@addUpdateListener
                cur.x = it.animatedValue as Int
                updateBubbleLayout()
            }
            start()
        }
        // 存最終位置（動畫中途被 hide 也沒關係）
        prefs.edit().putInt("x", targetX).putInt("y", lp.y).apply()
    }

    // ───────────────────────── 動畫 ─────────────────────────

    private fun startTicker() {
        ticker?.cancel()
        ticker = TimeAnimator().apply {
            setTimeListener { _, _, _ ->
                // 閃爍結束 → 回到持續狀態
                val f = flashState
                if (f != null && SystemClock.uptimeMillis() - flashStartMs >= flashMs(f)) {
                    flashState = null
                    if (cardView != null) updateCardText()
                }
                smoothLevel += (level - smoothLevel) * 0.25f
                bubbleView?.invalidate()
            }
            start()
        }
    }

    // ───────────────────────── 關閉圈 ─────────────────────────

    private fun showCloseTarget() {
        if (closeView != null) return
        val v = CloseTargetView(ctx)
        val lp = baseLp(dp(96f), dp(96f), touchable = false).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(40f)
        }
        if (runCatching { wm.addView(v, lp) }.isSuccess) closeView = v
    }

    private fun hideCloseTarget() {
        closeView?.let { v -> runCatching { wm.removeView(v) } }
        closeView = null
    }

    /** 圓點中心是否落在關閉圈內（以螢幕座標判斷）。 */
    private fun isOverCloseTarget(): Boolean {
        val lp = bubbleLp ?: return false
        val (sw, sh) = screenSize()
        val cx = lp.x + winSizePx / 2f
        val cy = lp.y + winSizePx / 2f
        val tx = sw / 2f
        val ty = sh - dp(40f) - dp(96f) / 2f
        return hypot(cx - tx, cy - ty) < dp(48f)
    }

    // ───────────────────────── 卡片 ─────────────────────────

    private fun toggleCard() {
        if (cardView != null) hideCard() else showCard()
    }

    private fun makeText(sizeSp: Float, color: Int, bold: Boolean = false) = TextView(ctx).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        maxLines = 3
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    private fun showCard() {
        val blp = bubbleLp ?: return
        hideCard()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = GradientDrawable().apply {
                cornerRadius = dp(12f).toFloat()
                setColor(hsl(220f, 0.15f, 0.14f, 0.94f))
                setStroke(dp(1f), hsl(220f, 0.12f, 0.30f, 0.9f))
            }
        }
        cardHeard = makeText(14f, hsl(210f, 0.20f, 0.92f), bold = true)
        cardResult = makeText(13f, hsl(210f, 0.15f, 0.78f))
        cardReason = makeText(12f, hsl(38f, 0.60f, 0.70f))
        card.addView(cardHeard)
        card.addView(cardResult)
        card.addView(cardReason)
        cardView = card
        updateCardText()

        val (sw, _) = screenSize()
        val right = isOnRightSide()
        val gap = dp(4f)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            if (right) {
                // 圓點在右邊 → 卡片放左邊，以右緣對齊
                gravity = Gravity.TOP or Gravity.END
                x = sw - (blp.x + insetPx) + gap
            } else {
                gravity = Gravity.TOP or Gravity.START
                x = blp.x + winSizePx - insetPx + gap
            }
            y = blp.y + insetPx
        }
        card.maxWidthCompat(dp(240f))
        if (runCatching { wm.addView(card, lp) }.isFailure) {
            cardView = null
            return
        }
        handler.removeCallbacks(hideCardRunnable)
        handler.postDelayed(hideCardRunnable, CARD_MS)
    }

    private fun hideCard() {
        handler.removeCallbacks(hideCardRunnable)
        cardView?.let { v -> runCatching { wm.removeView(v) } }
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
        if (baseState == BubbleState.PAUSED) {
            cardReason?.text = if (reason.isNullOrBlank()) "暫停中" else reason
            cardReason?.visibility = View.VISIBLE
        } else {
            cardReason?.visibility = View.GONE
        }
    }

    /** LinearLayout 沒有 maxWidth：限制每個 TextView 的寬度。 */
    private fun LinearLayout.maxWidthCompat(px: Int) {
        for (i in 0 until childCount) (getChildAt(i) as? TextView)?.maxWidth = px
    }

    // ───────────────────────── 圓點 View ─────────────────────────

    @SuppressLint("ViewConstructor")
    private inner class BubbleView(context: Context) : View(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val rect = RectF()

        private var downRawX = 0f
        private var downRawY = 0f
        private var downX = 0
        private var downY = 0
        private var dragging = false
        private var overTarget = false

        override fun onDraw(canvas: Canvas) {
            val now = SystemClock.uptimeMillis()
            val cx = width / 2f
            val cy = height / 2f
            val r = dotSizePx / 2f
            val f = flashState
            val state = f ?: baseState

            val color: Int
            var dotAlpha = 0.92f
            when (state) {
                BubbleState.LISTENING -> { color = hsl(210f, 0.35f, 0.60f); dotAlpha = 0.85f }
                BubbleState.HEARING -> color = hsl(195f, 0.70f, 0.62f)
                BubbleState.THINKING -> color = hsl(270f, 0.60f, 0.62f)
                BubbleState.SUCCESS -> color = hsl(150f, 0.50f, 0.50f)
                BubbleState.NOT_COMMAND -> color = hsl(36f, 0.75f, 0.45f)
                BubbleState.FAILED -> color = hsl(0f, 0.80f, 0.55f)
                BubbleState.BLOCKED -> color = hsl(40f, 0.95f, 0.55f)
                BubbleState.PAUSED -> { color = hsl(220f, 0.08f, 0.50f); dotAlpha = 0.80f }
            }

            // 閃爍：每 0.6 秒一個亮暗週期；成功 1.2 秒，失敗／沒做 3 秒（倬 2026-12-06：紅、黃一閃就過，看不到）
            if (f != null) {
                val t = ((now - flashStartMs).coerceAtLeast(0L)).toFloat() / PULSE_MS
                val pulse = 0.5f + 0.5f * sin((t * 2f * PI - PI / 2).toFloat())
                dotAlpha = 0.65f + 0.35f * pulse
            }

            // 外圈
            ring.color = color
            when (state) {
                BubbleState.LISTENING -> {
                    val phase = (now % BREATH_MS).toFloat() / BREATH_MS
                    val a = 0.15f + 0.30f * (0.5f + 0.5f * sin((phase * 2 * PI).toFloat()))
                    ring.strokeWidth = dp(2f).toFloat()
                    ring.alpha = (a * 255).toInt()
                    canvas.drawCircle(cx, cy, r + dp(3f), ring)
                }
                BubbleState.HEARING -> {
                    val maxExtra = (width / 2f) - r - dp(1.5f)
                    val extra = dp(2f) + (maxExtra - dp(2f)) * smoothLevel
                    ring.strokeWidth = dp(2.5f).toFloat()
                    ring.alpha = (255 * (0.35f + 0.45f * smoothLevel)).toInt()
                    canvas.drawCircle(cx, cy, r + extra, ring)
                }
                BubbleState.THINKING -> {
                    val rr = r + dp(4f)
                    rect.set(cx - rr, cy - rr, cx + rr, cy + rr)
                    ring.strokeWidth = dp(2.5f).toFloat()
                    ring.strokeCap = Paint.Cap.ROUND
                    ring.alpha = 220
                    val start = (now % 1000L) * 360f / 1000f
                    canvas.drawArc(rect, start, 100f, false, ring)
                    ring.alpha = 90
                    canvas.drawArc(rect, start + 180f, 60f, false, ring)
                    ring.strokeCap = Paint.Cap.BUTT
                }
                BubbleState.SUCCESS, BubbleState.NOT_COMMAND, BubbleState.FAILED, BubbleState.BLOCKED -> {
                    ring.strokeWidth = dp(2f).toFloat()
                    ring.alpha = (dotAlpha * 0.6f * 255).toInt()
                    canvas.drawCircle(cx, cy, r + dp(4f), ring)
                }
                BubbleState.PAUSED -> Unit
            }

            // 本體（拖到關閉圈上方時稍微縮小提示）
            val bodyR = if (overTarget) r * 0.85f else r
            fill.color = color
            fill.alpha = (dotAlpha * 255).toInt()
            canvas.drawCircle(cx, cy, bodyR, fill)

            // 中間圖示：白色 alpha 0.9
            icon.color = Color.WHITE
            icon.alpha = (0.9f * 255).toInt()
            icon.strokeWidth = dp(2f).toFloat()
            if (state == BubbleState.PAUSED) drawPause(canvas, cx, cy) else drawMic(canvas, cx, cy)
        }

        private fun drawPause(c: Canvas, cx: Float, cy: Float) {
            val h = dp(7f).toFloat()
            val gap = dp(3.5f).toFloat()
            icon.strokeWidth = dp(3f).toFloat()
            c.drawLine(cx - gap, cy - h, cx - gap, cy + h, icon)
            c.drawLine(cx + gap, cy - h, cx + gap, cy + h, icon)
        }

        /** 簡單線條麥克風：膠囊頭＋U 形托架＋支桿＋底座。 */
        private fun drawMic(c: Canvas, cx: Float, cy: Float) {
            val u = dp(1f).toFloat()
            // 膠囊
            rect.set(cx - 3.5f * u, cy - 10f * u, cx + 3.5f * u, cy + 2f * u)
            c.drawRoundRect(rect, 3.5f * u, 3.5f * u, icon)
            // U 形托架
            rect.set(cx - 7f * u, cy - 6f * u, cx + 7f * u, cy + 6f * u)
            c.drawArc(rect, 0f, 180f, false, icon)
            // 支桿與底座
            c.drawLine(cx, cy + 6f * u, cx, cy + 9.5f * u, icon)
            c.drawLine(cx - 4f * u, cy + 9.5f * u, cx + 4f * u, cy + 9.5f * u, icon)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val lp = bubbleLp ?: return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    downRawX = e.rawX; downRawY = e.rawY
                    downX = lp.x; downY = lp.y
                    dragging = false
                    overTarget = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downRawX
                    val dy = e.rawY - downRawY
                    if (!dragging && hypot(dx, dy) > touchSlop) {
                        dragging = true
                        hideCard()
                        showCloseTarget()
                    }
                    if (dragging) {
                        lp.x = downX + dx.toInt()
                        lp.y = downY + dy.toInt()
                        updateBubbleLayout()
                        val over = isOverCloseTarget()
                        if (over != overTarget) {
                            overTarget = over
                            closeView?.setActive(over)
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        val close = overTarget
                        dragging = false
                        overTarget = false
                        hideCloseTarget()
                        if (close) {
                            onClose()
                            // 主線若沒有把圓點收掉，回彈貼邊
                            if (isShowing) snapToEdge()
                        } else {
                            snapToEdge()
                        }
                    } else {
                        performClick()
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        dragging = false
                        overTarget = false
                        hideCloseTarget()
                        snapToEdge()
                    }
                    return true
                }
            }
            return false
        }

        override fun performClick(): Boolean {
            super.performClick()
            toggleCard()
            return true
        }

        override fun onConfigurationChanged(newConfig: Configuration?) {
            super.onConfigurationChanged(newConfig)
            // 轉向後螢幕尺寸改變：收卡片、把位置夾回螢幕內
            post {
                hideCard()
                val cur = bubbleLp ?: return@post
                clampInto(cur)
                updateBubbleLayout()
                savePosition()
            }
        }
    }

    // ───────────────────────── 關閉圈 View ─────────────────────────

    @SuppressLint("ViewConstructor")
    private inner class CloseTargetView(context: Context) : View(context) {
        private var active = false
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = Color.WHITE
        }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, resources.displayMetrics)
        }

        fun setActive(a: Boolean) {
            active = a
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f - dp(6f)
            val r = dp(28f) * (if (active) 1.15f else 1f)
            fill.color = if (active) hsl(0f, 0.55f, 0.50f, 0.92f) else hsl(220f, 0.12f, 0.18f, 0.85f)
            canvas.drawCircle(cx, cy, r, fill)
            stroke.strokeWidth = dp(1f).toFloat()
            stroke.alpha = 120
            canvas.drawCircle(cx, cy, r, stroke)
            // ✕
            val s = dp(7f).toFloat()
            stroke.strokeWidth = dp(2.5f).toFloat()
            stroke.alpha = 235
            canvas.drawLine(cx - s, cy - s, cx + s, cy + s, stroke)
            canvas.drawLine(cx + s, cy - s, cx - s, cy + s, stroke)
            // 文字
            text.alpha = 220
            canvas.drawText("關閉", cx, min(height.toFloat() - dp(2f), cy + r + dp(14f)), text)
        }
    }

    companion object {
        private const val PULSE_MS = 600L
        /** 結果閃多久：成功一下就好，失敗、沒做要讓人看得到 */
        fun flashMs(state: BubbleState): Long = if (state == BubbleState.SUCCESS) 1_200L else 3_000L
        private const val BREATH_MS = 2400L
        private const val CARD_MS = 4000L

        /** HSL（h 0～360，s／l 0～1）轉 ARGB。 */
        fun hsl(h: Float, s: Float, l: Float, alpha: Float = 1f): Int {
            val c = (1f - abs(2f * l - 1f)) * s
            val hp = (h % 360f) / 60f
            val x = c * (1f - abs(hp % 2f - 1f))
            val (r1, g1, b1) = when {
                hp < 1f -> Triple(c, x, 0f)
                hp < 2f -> Triple(x, c, 0f)
                hp < 3f -> Triple(0f, c, x)
                hp < 4f -> Triple(0f, x, c)
                hp < 5f -> Triple(x, 0f, c)
                else -> Triple(c, 0f, x)
            }
            val m = l - c / 2f
            fun ch(v: Float) = ((v + m) * 255f).roundToInt().coerceIn(0, 255)
            return Color.argb((alpha * 255f).roundToInt().coerceIn(0, 255), ch(r1), ch(g1), ch(b1))
        }
    }
}
