package tw.hoonsor.voicehub.panel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.util.Base64
import android.util.Log
import android.util.LruCache
import com.caverock.androidsvg.RenderOptions
import com.caverock.androidsvg.SVG
import java.io.ByteArrayOutputStream

/**
 * 把 IconSpec 畫成 Bitmap（面板按鈕與設定畫面共用）。
 * - builtin：PixelIcons 最近鄰放大（不模糊，保留像素邊）
 * - iconify：AndroidSVG 解析 SVG；pixelate 時先畫成 24×24 再最近鄰放大
 * - image：Base64 PNG 解碼後最近鄰放大
 * - text：圓角方塊中央 1～2 個字
 * 任何失敗都改畫內建 "star"，不讓面板出現空白按鈕。
 */
object PanelIcons {
    private const val TAG = "PanelIcons"
    private const val SVG_PIXEL_CELLS = 24

    /** 單色 SVG（fill="currentColor"）沒上色時用的預設顏色：淺色，暗底上看得到 */
    private const val DEFAULT_SVG_COLOR = "#EEF0F6"
    private const val TEXT_BG = 0xFF2A3350.toInt()

    private val cache = object : LruCache<String, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private fun key(spec: IconSpec, sizePx: Int): String =
        "${spec.kind}|${spec.ref}|${spec.data.length}:${spec.data.hashCode()}|${spec.color}|${spec.pixelate}|$sizePx"

    /** 只看快取，不畫（給 Compose 第一幀用，避免閃爍） */
    fun peek(spec: IconSpec, sizePx: Int): Bitmap? = cache.get(key(spec, sizePx.coerceAtLeast(1)))

    fun render(ctx: Context, spec: IconSpec, sizePx: Int): Bitmap {
        val size = sizePx.coerceIn(1, 1024)
        val k = key(spec, size)
        cache.get(k)?.let { return it }
        val bmp = runCatching {
            when (spec.kind) {
                "builtin" -> renderBuiltin(spec.ref, spec.color, size)
                "iconify" -> renderSvg(spec, size)
                "image" -> renderImage(spec.data, size)
                "text" -> renderText(ctx, spec, size)
                else -> null
            }
        }.onFailure { Log.w(TAG, "畫圖示失敗 ${spec.kind}/${spec.ref}：${it.message}") }.getOrNull()
            ?: fallback(size)
        cache.put(k, bmp)
        return bmp
    }

    /** 相簿圖片 → 置中裁成正方形 → 縮成 cells×cells → PNG Base64（存進 IconSpec.data） */
    fun pixelateImage(src: Bitmap, cells: Int = 24): String {
        val c = cells.coerceIn(8, 64)
        val side = minOf(src.width, src.height)
        val square = Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
        // 縮小時用 filter=true 取平均色，比較像真的像素畫；放大時才用最近鄰
        val small = Bitmap.createScaledBitmap(square, c, c, true)
        val out = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.PNG, 100, out)
        if (small !== square) small.recycle()
        if (square !== src) square.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    // ── 各種類 ──

    private fun renderBuiltin(name: String, color: Int?, size: Int): Bitmap? =
        PixelIcons.bitmap(name, color)?.let { nearest(it, size) }

    private fun renderSvg(spec: IconSpec, size: Int): Bitmap? {
        if (spec.data.isBlank()) return null
        // 單色圖示多半用 currentColor；先換成淺色，上色時再用 SRC_IN 蓋掉
        val svg = SVG.getFromString(spec.data.replace("currentColor", DEFAULT_SVG_COLOR))
        if (svg.documentViewBox == null) {
            val w = svg.documentWidth
            val h = svg.documentHeight
            if (w > 0 && h > 0) svg.setDocumentViewBox(0f, 0f, w, h)
        }
        val drawSize = if (spec.pixelate) SVG_PIXEL_CELLS else size
        val bmp = Bitmap.createBitmap(drawSize, drawSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        svg.renderToCanvas(canvas, RenderOptions().viewPort(0f, 0f, drawSize.toFloat(), drawSize.toFloat()))
        spec.color?.let { canvas.drawColor(it, PorterDuff.Mode.SRC_IN) }
        return if (spec.pixelate) nearest(bmp, size).also { if (it !== bmp) bmp.recycle() } else bmp
    }

    private fun renderImage(data: String, size: Int): Bitmap? {
        if (data.isBlank()) return null
        val bytes = Base64.decode(data, Base64.DEFAULT)
        val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        return nearest(src, size).also { if (it !== src) src.recycle() }
    }

    private fun renderText(ctx: Context, spec: IconSpec, size: Int): Bitmap {
        val text = firstChars(spec.ref.ifBlank { "?" }, 2)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = spec.color ?: TEXT_BG }
        val r = size * 0.22f
        canvas.drawRoundRect(RectF(0f, 0f, size.toFloat(), size.toFloat()), r, r, bg)
        val fg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (spec.color != null && luminance(spec.color) > 0.6) 0xFF1B1D26.toInt() else Color.WHITE
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            textSize = size * (if (text.codePointCount(0, text.length) >= 2) 0.40f else 0.56f) *
                ctx.resources.configuration.fontScale.coerceIn(0.85f, 1.15f)
        }
        val bounds = Rect()
        fg.getTextBounds(text, 0, text.length, bounds)
        canvas.drawText(text, size / 2f, size / 2f - bounds.exactCenterY(), fg)
        return bmp
    }

    private fun fallback(size: Int): Bitmap =
        runCatching { renderBuiltin("star", null, size) }.getOrNull()
            ?: Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)

    /** 最近鄰放大（Paint filterBitmap=false），保留像素方塊 */
    private fun nearest(src: Bitmap, size: Int): Bitmap {
        if (src.width == size && src.height == size) return src
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val paint = Paint().apply { isFilterBitmap = false; isAntiAlias = false; isDither = false }
        Canvas(out).drawBitmap(src, Rect(0, 0, src.width, src.height), Rect(0, 0, size, size), paint)
        return out
    }

    private fun firstChars(s: String, n: Int): String {
        val t = s.trim()
        val count = t.codePointCount(0, t.length)
        return if (count <= n) t else t.substring(0, t.offsetByCodePoints(0, n))
    }

    private fun luminance(argb: Int): Double =
        (0.299 * ((argb shr 16) and 0xFF) + 0.587 * ((argb shr 8) and 0xFF) + 0.114 * (argb and 0xFF)) / 255.0
}
