package tw.hoonsor.voicehub.dev

import android.app.Activity
import android.app.Instrumentation
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import java.io.File
import java.util.Locale
import tw.hoonsor.voicehub.R

/**
 * 把小工具的預覽版面（previewLayout）渲染成預覽圖（previewImage），只在 debug 版。
 * 桌面 App 多半只讀 previewImage，所以兩種都要有；改了預覽版面就重跑一次（用法見 AGENTS.md）。
 */
class WidgetPreviewRenderer : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        // 固定語言、字級與密度，圖不會因為模擬器設定而不同
        val config = Configuration(targetContext.resources.configuration).apply {
            setLocale(Locale.TAIWAN)
            fontScale = 1f
            densityDpi = 480
        }
        val ctx = ContextThemeWrapper(targetContext.createConfigurationContext(config), android.R.style.Theme_DeviceDefault)
        val out = Bundle()
        runOnMainSync {
            SPECS.forEach { (layout, spec) ->
                val d = 480 / 160f
                val v = LayoutInflater.from(ctx).inflate(layout, FrameLayout(ctx), false)
                v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, maxOf(v.paddingBottom, (spec.bottomDp * d).toInt()))
                v.measure(
                    View.MeasureSpec.makeMeasureSpec((WIDTH_DP * d).toInt(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                v.layout(0, 0, v.measuredWidth, v.measuredHeight)
                val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
                v.draw(Canvas(bmp))
                val file = File(targetContext.getExternalFilesDir(null), "${spec.name}.png")
                file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                out.putString(spec.name, "${file.path} ${v.width}x${v.height}")
            }
        }
        finish(Activity.RESULT_OK, out)
    }

    private data class Spec(val name: String, val bottomDp: Int)

    private companion object {
        const val WIDTH_DP = 320 // 約 4 格寬
        val SPECS = mapOf(
            R.layout.widget_jump_preview to Spec("widget_jump_preview_image", 8),
            R.layout.widget_outcome_preview to Spec("widget_outcome_preview_image", 12),
            R.layout.widget_radar_preview to Spec("widget_radar_preview_image", 12),
            R.layout.widget_studio_image_preview to Spec("widget_studio_image_preview_image", 12),
            R.layout.widget_studio_deck_preview to Spec("widget_studio_deck_preview_image", 12),
            R.layout.widget_studio_motion_preview to Spec("widget_studio_motion_preview_image", 12),
        )
    }
}
