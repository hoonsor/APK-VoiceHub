package tw.hoonsor.voicehub.indicator

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextPaint
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import tw.hoonsor.voicehub.command.CommandBubble.Companion.hsl
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sin

/**
 * 一個來源的錄音膠囊（一個無障礙疊加層視窗）：紅點（呼吸閃爍）＋ 4 根音波條（假動畫）＋ 經過時間。
 * 暫停時紅點改成不閃的灰點、音波條停住、時間停住。
 *
 * - 只用 TYPE_ACCESSIBILITY_OVERLAY（[ctx] 必須是語音總控的無障礙服務），才蓋得住狀態列與鎖定畫面。
 * - 不攔觸控、不搶焦點（FLAG_NOT_TOUCHABLE＋FLAG_NOT_FOCUSABLE）。
 * - 位置由 [RecordingIndicator] 統一排（[place]）；這裡只管畫與寬度。
 * - 所有方法都必須在主執行緒呼叫。
 */
internal class RecordingCapsule(
    private val ctx: Context,
    entry: RecordingIndicatorLogic.Entry,
    private val textSp: Float,
    private val onConfigChanged: () -> Unit,
) {
    var entry: RecordingIndicatorLogic.Entry = entry
        set(v) { field = v; view?.invalidate() }

    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    private var view: CapsuleView? = null
    private var lp: WindowManager.LayoutParams? = null
    private val density get() = ctx.resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    val isAdded get() = view != null

    /** 加視窗；失敗回 false（呼叫端記紀錄、回 0 給對方） */
    fun add(x: Int, y: Int, height: Int): Boolean {
        if (view != null) return true
        val w = wm ?: return false
        val v = CapsuleView(ctx)
        val p = WindowManager.LayoutParams(
            widthFor(height), height, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            title = "VoiceHubRecordingCapsule"
            v.contentDescription = entry.label.ifBlank { "錄音中" }
        }
        if (runCatching { w.addView(v, p) }.isFailure) return false
        view = v
        lp = p
        return true
    }

    /** 移到新位置／新高度；寬度依目前時間的位數重算 */
    fun place(x: Int, y: Int, height: Int) {
        val v = view ?: return
        val p = lp ?: return
        val newW = widthFor(height)
        if (p.x == x && p.y == y && p.height == height && p.width == newW) return
        p.x = x; p.y = y; p.height = height; p.width = newW
        runCatching { wm?.updateViewLayout(v, p) }
    }

    fun remove() {
        view?.let { v -> v.stop(); runCatching { wm?.removeView(v) } }
        view = null
        lp = null
    }

    /** 目前內容需要的寬度（像素）；量測用 [RecordingIndicatorLogic.widthTemplate]，數字跳動時寬度不抖 */
    fun widthFor(height: Int): Int {
        val h = height.toFloat()
        val text = currentText()
        val tw = textPaint(h).measureText(RecordingIndicatorLogic.widthTemplate(text))
        return ceil(padOuter(h) * 2 + dotD(h) + dp(GAP_DP) + barsW() + dp(GAP_DP) + tw).toInt() + 2
    }

    private fun currentText(): String = RecordingIndicatorLogic.formatElapsed(
        RecordingIndicatorLogic.elapsedMs(entry, System.currentTimeMillis(), SystemClock.elapsedRealtime()),
    )

    // 尺寸（依膠囊高度等比，太小時有下限）
    private fun padOuter(h: Float) = max(dp(9f), h * 0.36f)
    private fun dotD(h: Float) = max(dp(6f), h * 0.28f)
    private fun barsW() = 4 * dp(BAR_W_DP) + 3 * dp(BAR_GAP_DP)

    private var paintCache: TextPaint? = null
    private fun textPaint(h: Float): TextPaint = paintCache ?: TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        // 等寬數字：時間每秒跳動時不會左右晃
        fontFeatureSettings = "tnum"
        textSize = textSp * ctx.resources.displayMetrics.scaledDensity
        color = TEXT_LIGHT
    }.also { paintCache = it }

    @SuppressLint("ViewConstructor")
    private inner class CapsuleView(context: Context) : View(context) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(1f) }
        private val pill = RectF()
        private val tmp = RectF()
        private var lastLen = -1L
        private val tick = Runnable { invalidate() }

        fun stop() = removeCallbacks(tick)

        override fun onDraw(canvas: Canvas) {
            val e = entry
            val h = height.toFloat()
            val w = width.toFloat()
            val r = h / 2f
            val cy = h / 2f
            val now = SystemClock.uptimeMillis()
            // 底與邊框：沿用指令膠囊「暫停」狀態的深色（黑底＋深灰邊）
            pill.set(0f, 0f, w, h)
            fill.color = Color.BLACK
            canvas.drawRoundRect(pill, r, r, fill)
            stroke.color = BORDER_DARK
            tmp.set(pill); tmp.inset(stroke.strokeWidth / 2f, stroke.strokeWidth / 2f)
            canvas.drawRoundRect(tmp, r, r, stroke)

            var x = padOuter(h)
            // 紅點：錄音中呼吸閃爍；暫停時不閃的灰點
            val d = dotD(h)
            if (e.paused) {
                fill.color = PAUSED_DOT
            } else {
                val k = 0.5f + 0.5f * sin(2.0 * Math.PI * (now % BREATH_MS) / BREATH_MS).toFloat()
                fill.color = Color.argb((110 + 145 * k).toInt(), Color.red(REC_RED), Color.green(REC_RED), Color.blue(REC_RED))
            }
            canvas.drawCircle(x + d / 2f, cy, d / 2f, fill)
            x += d + dp(GAP_DP)

            // 音波條：假動畫；暫停時停在低位
            val bw = dp(BAR_W_DP)
            val minH = dp(3f)
            val maxH = h * 0.52f
            fill.color = if (e.paused) PAUSED_DOT else BAR_COLOR
            for (i in 0 until 4) {
                val k = if (e.paused) 0.15f else 0.5f + 0.5f * sin((now / 160.0 + i * 1.9) + i * i * 0.7).toFloat()
                val bh = minH + (maxH - minH) * k * BAR_FACTORS[i]
                val bx = x + i * (bw + dp(BAR_GAP_DP))
                tmp.set(bx, cy - bh / 2f, bx + bw, cy + bh / 2f)
                canvas.drawRoundRect(tmp, bw / 2f, bw / 2f, fill)
            }
            x += barsW() + dp(GAP_DP)

            // 經過時間
            val text = currentText()
            val tp = textPaint(h)
            tp.color = if (e.paused) PAUSED_TEXT else TEXT_LIGHT
            val fm = tp.fontMetrics
            canvas.drawText(text, x, cy - (fm.ascent + fm.descent) / 2f, tp)

            // 時間位數變了（9:59→10:00）就請管理者重排寬度
            val len = text.length.toLong()
            if (lastLen != -1L && len != lastLen) post { onConfigChanged() }
            lastLen = len

            // 錄音中約 15 fps（音波與呼吸夠順又省電）；暫停時每秒一次就夠
            removeCallbacks(tick)
            postDelayed(tick, if (e.paused) 1_000L else FRAME_MS)
        }

        override fun onConfigurationChanged(newConfig: Configuration?) {
            super.onConfigurationChanged(newConfig)
            // 轉向後螢幕尺寸與鏡頭孔位置都會變：等新的 insets 生效再重排
            post { onConfigChanged() }
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(tick)
            super.onDetachedFromWindow()
        }
    }

    companion object {
        private const val GAP_DP = 6f
        private const val BAR_W_DP = 2.5f
        private const val BAR_GAP_DP = 2.5f
        private const val BREATH_MS = 1_600L
        private const val FRAME_MS = 66L
        private val BAR_FACTORS = floatArrayOf(0.65f, 1f, 0.85f, 0.55f)
        /** 與指令膠囊相同的深色邊框、淺色字、暫停灰 */
        private val BORDER_DARK = Color.rgb(0x2A, 0x2E, 0x38)
        private val TEXT_LIGHT = hsl(210f, 0.20f, 0.93f)
        private val PAUSED_TEXT = Color.rgb(0x8A, 0x8F, 0x9C)
        private val PAUSED_DOT = Color.rgb(0x6B, 0x70, 0x7C)
        private val REC_RED = hsl(3f, 0.80f, 0.56f)
        private val BAR_COLOR = hsl(195f, 0.55f, 0.72f)
    }
}
