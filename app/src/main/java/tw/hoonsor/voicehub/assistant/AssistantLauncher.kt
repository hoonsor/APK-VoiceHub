package tw.hoonsor.voicehub.assistant

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings as SysSettings
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/** 從背景叫出對話畫面（音量鍵手勢、喚醒詞共用） */
object AssistantLauncher {
    private val main = Handler(Looper.getMainLooper())

    /**
     * 叫出對話畫面。無障礙服務本身就能從背景開畫面；是預設數位助理時走系統助理通道；
     * 否則用「顯示在其他應用程式上層」權限開畫面。Android 15 起光有權限不夠，
     * 還必須真的有一個看得見的上層視窗，所以先放一個 1 像素的透明視窗再開，開完拿掉。
     * 1.5 秒內畫面沒出現（被系統或 ColorOS 擋下）就改發通知讓倬點。
     */
    /**
     * 從背景開一個自己的畫面（指令模式的開關跳板用）：無障礙服務 → 1 像素上層視窗。
     * 跟 [launch] 一樣的通道，但不走數位助理、不檢查畫面有沒有出現；都不行回傳 null。
     */
    fun startFromBackground(ctx: Context, open: Intent, log: (String) -> Unit): String? {
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        (ctx as? AccessibilityService ?: VolumeAccessibilityService.instance)?.let { a11y ->
            if (runCatching { a11y.startActivity(open) }.isSuccess) return "無障礙通道"
        }
        if (!SysSettings.canDrawOverlays(ctx)) return null
        val wm = ctx.getSystemService(WindowManager::class.java)
        val pixel = View(ctx)
        val added = runCatching {
            wm.addView(
                pixel,
                WindowManager.LayoutParams(
                    1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                    PixelFormat.TRANSLUCENT,
                ).apply { gravity = Gravity.TOP or Gravity.START },
            )
        }.isSuccess
        main.postDelayed({
            runCatching { ctx.startActivity(open) }.onFailure { log("開啟畫面失敗：${it.javaClass.simpleName}") }
        }, 120)
        main.postDelayed({ if (added) runCatching { wm.removeView(pixel) } }, 1500)
        return "上層視窗開啟"
    }

    fun launch(ctx: Context, log: (String) -> Unit): String {
        val open = Intent(ctx, AssistantActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        (ctx as? AccessibilityService ?: VolumeAccessibilityService.instance)?.let { a11y ->
            if (runCatching { a11y.startActivity(open) }.isSuccess) return "無障礙通道"
        }
        VoiceService.instance?.let { vis ->
            if (runCatching { vis.showSession(Bundle(), 0) }.isSuccess) return "數位助理通道"
        }
        if (!SysSettings.canDrawOverlays(ctx)) {
            VolumeGestureService.tapNotification(ctx, "沒有「顯示在其他應用程式上層」權限，無法直接跳出（設定頁可開啟）")
            return "缺少上層顯示權限，改發通知"
        }
        val wm = ctx.getSystemService(WindowManager::class.java)
        val pixel = View(ctx)
        val added = runCatching {
            wm.addView(
                pixel,
                WindowManager.LayoutParams(
                    1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                    PixelFormat.TRANSLUCENT,
                ).apply { gravity = Gravity.TOP or Gravity.START },
            )
        }.isSuccess
        val requestedAt = SystemClock.elapsedRealtime()
        // 等透明視窗真的畫出來再開（太早開，系統還不認得它是看得見的視窗）
        main.postDelayed({
            runCatching { ctx.startActivity(open) }
                .onFailure { log("開啟對話畫面失敗：${it.javaClass.simpleName}") }
        }, 120)
        main.postDelayed({
            if (added) runCatching { wm.removeView(pixel) }
            if (AssistantActivity.lastResumedAt < requestedAt) {
                log("對話畫面沒有出現（被系統擋下），改發通知")
                VolumeGestureService.tapNotification(ctx, "系統擋下了直接跳出：請到 設定 › 音量鍵叫出 打開「無障礙服務」")
            }
        }, 1500)
        return if (added) "上層視窗開啟" else "上層視窗建立失敗，仍嘗試開啟"
    }
}
