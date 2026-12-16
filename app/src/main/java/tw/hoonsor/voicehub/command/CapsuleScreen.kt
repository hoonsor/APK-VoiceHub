package tw.hoonsor.voicehub.command

import android.graphics.RectF
import android.os.Build
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 讀目前螢幕的寬度、狀態列高度與「正上方的鏡頭孔」。
 * 從 [CommandCapsule.computeFrame] 抽出來，讓錄音膠囊（indicator/RecordingCapsule）用同一套規則找孔，
 * 兩個膠囊才會在同一個高度。邏輯與抽出前完全相同。
 */
internal object CapsuleScreen {

    data class Probe(
        val screenW: Int,
        val statusH: Int,
        /** 系統回報的原始 boundingRects（記 log 用） */
        val raw: List<CapsuleGeometry.Box>,
        /** Android 12 起 cutoutPath 的外框（記 log 用） */
        val pathBox: CapsuleGeometry.Box?,
        /** 實際採用的候選矩形（記 log 用） */
        val rects: List<CapsuleGeometry.Box>,
        /** 挑出的鏡頭孔；沒有（或只有角落、很大的瀏海）＝null */
        val hole: CapsuleGeometry.Box?,
    )

    fun probe(w: WindowManager, density: Float): Probe {
        fun dp(v: Float) = v * density
        val metrics = w.currentWindowMetrics
        val insets = metrics.windowInsets
        val screenW = metrics.bounds.width()
        val statusH = insets.getInsets(WindowInsets.Type.statusBars()).top.takeIf { it > 0 } ?: dp(24f).roundToInt()
        val cut = insets.displayCutout
        // Android 12 起有鏡頭孔的實際形狀，比 boundingRects（常從螢幕頂端算起）準
        val pathBox = if (Build.VERSION.SDK_INT >= 31) cut?.cutoutPath?.let { path ->
            val r = RectF(); path.computeBounds(r, true)
            CapsuleGeometry.Box(r.left.roundToInt(), r.top.roundToInt(), r.right.roundToInt(), r.bottom.roundToInt()).takeIf { it.width > 0 && it.height > 0 }
        } else null
        val raw = cut?.boundingRects.orEmpty().map { CapsuleGeometry.Box(it.left, it.top, it.right, it.bottom) }
        val rects = if (pathBox != null && raw.size <= 1) listOf(pathBox) else raw.map { CapsuleGeometry.normalizeHole(it) }
        // 只把「靠近水平中央的小孔」當鏡頭孔（Reno 14F 是正中間的打孔）；角落或很大的瀏海（模擬器的 hole 模擬是左上角 136px）
        // 照著包會跑出螢幕或變很高，這時改用「螢幕中央、狀態列中線」
        val small = dp(60f)
        val hole = CapsuleGeometry.pickHole(
            rects.filter { it.width <= small && it.height <= small && abs(it.centerX - screenW / 2f) <= screenW * 0.2f },
            screenW, max(statusH, dp(48f).roundToInt()),
        )
        return Probe(screenW, statusH, raw, pathBox, rects, hole)
    }
}
