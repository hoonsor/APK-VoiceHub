package tw.hoonsor.voicehub.panel

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings as SysSettings
import android.service.quicksettings.TileService
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 按鈕面板（F34）的開關入口：快速設定磚、設定頁都呼叫這裡。所有方法都必須在主執行緒呼叫。
 *
 * 開啟順序：先把浮動視窗加到畫面上，再啟動前景服務 [PanelService]。
 * 原因：Android 15 起「有懸浮視窗權限」要搭配「畫面上已有可見的浮動視窗」才能從背景（例如快速設定磚）啟動前景服務；
 * 先顯示視窗就一定符合。前景服務只負責常駐通知與讓系統不要殺掉程序，視窗本身由 [PanelWindow] 管理。
 */
object PanelControl {
    private const val TAG = "PanelControl"

    private val _showing = MutableStateFlow(false)
    /** 面板是否顯示中（設定頁、快速設定磚顯示用） */
    val showing: StateFlow<Boolean> = _showing.asStateFlow()

    /** 面板自己改了設定（在面板上調大小）就加 1：設定頁看到後重讀，避免舊資料蓋回去 */
    val externalEdits = MutableStateFlow(0)

    /** 目前的浮動視窗（只在主執行緒存取） */
    internal var window: PanelWindow? = null
        private set

    fun canDraw(ctx: Context): Boolean = SysSettings.canDrawOverlays(ctx)

    /** 開啟面板；沒有懸浮視窗權限時開啟系統授權頁並說明 */
    fun start(ctx: Context) {
        if (!canDraw(ctx)) {
            openOverlaySettings(ctx)
            return
        }
        showWindow(ctx)
        try {
            ctx.startForegroundService(Intent(ctx, PanelService::class.java))
        } catch (e: Exception) {
            // 前景服務起不來時面板仍可用，只是 APP 在背景久了可能被系統收掉
            Log.w(TAG, "startForegroundService failed", e)
        }
    }

    fun stop(ctx: Context) {
        hideWindow()
        runCatching { ctx.stopService(Intent(ctx, PanelService::class.java)) }
    }

    fun toggle(ctx: Context) {
        if (_showing.value) stop(ctx) else start(ctx)
    }

    /** 設定改了之後通知面板重讀設定並重畫（面板沒開就什麼都不做） */
    fun refresh(@Suppress("UNUSED_PARAMETER") ctx: Context) {
        window?.reload()
    }

    /** 開啟「顯示在其他應用程式上層」授權頁並用 Toast 說明 */
    fun openOverlaySettings(ctx: Context) {
        Toast.makeText(ctx.applicationContext, "按鈕面板要浮在其他 APP 上面，請允許「顯示在其他應用程式上層」後再開一次", Toast.LENGTH_LONG).show()
        runCatching { ctx.startActivity(overlaySettingsIntent(ctx)) }
            .onFailure { Log.w(TAG, "open overlay settings failed", it) }
    }

    fun overlaySettingsIntent(ctx: Context): Intent =
        Intent(SysSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** 顯示浮動視窗（已顯示就不重複加） */
    internal fun showWindow(ctx: Context) {
        val w = window ?: PanelWindow(ctx.applicationContext).also { window = it }
        if (w.show()) setShowing(ctx, true) else {
            window = null
            setShowing(ctx, false)
        }
    }

    /** 移除浮動視窗 */
    internal fun hideWindow() {
        val w = window ?: return
        window = null
        w.remove()
        setShowing(w.context, false)
    }

    private fun setShowing(ctx: Context, v: Boolean) {
        if (_showing.value == v) return
        _showing.value = v
        runCatching { TileService.requestListeningState(ctx, ComponentName(ctx, PanelTileService::class.java)) }
    }
}
