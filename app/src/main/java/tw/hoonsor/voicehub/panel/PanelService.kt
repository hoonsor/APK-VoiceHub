package tw.hoonsor.voicehub.panel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings as SysSettings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import kotlinx.coroutines.launch
import tw.hoonsor.voicehub.Graph
import tw.hoonsor.voicehub.R
import tw.hoonsor.voicehub.ui.MainActivity
import kotlin.math.roundToInt

/**
 * 按鈕面板的前景服務：常駐通知「按鈕面板顯示中」（含「關閉面板」），讓系統不要收掉程序。
 * 浮動視窗由 [PanelWindow] 管理（[PanelControl] 會先顯示視窗再啟動本服務，見該檔說明）。
 *
 * intent action：
 * - 無／[ACTION_REFRESH]：確保視窗顯示；REFRESH 時重讀設定並重畫
 * - [ACTION_STOP]：關閉面板（通知上的按鈕）
 */
class PanelService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            PanelControl.hideWindow()
            stopSelf()
            return START_NOT_STICKY
        }
        channel()
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(ONGOING_ID, ongoing(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(ONGOING_ID, ongoing())
            }
        } catch (e: Exception) {
            Log.w(TAG, "startForeground failed", e)
        }
        if (!SysSettings.canDrawOverlays(this)) {
            PanelControl.hideWindow()
            stopSelf()
            return START_NOT_STICKY
        }
        val existed = PanelControl.window != null
        PanelControl.showWindow(this)
        if (PanelControl.window == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (existed && intent?.action == ACTION_REFRESH) PanelControl.window?.reload()
        // 先把各 APP 的動作目錄抓好，第一次按按鈕才不會等
        Graph.appScope.launch {
            val reg = Graph.registry
            if (reg.catalogs.value.none { !it.builtin }) runCatching { reg.refresh() }
        }
        // 程序被收掉後不自動重啟：背景重啟前景服務在新版 Android 會被擋，交給使用者再按磚開啟
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        PanelControl.hideWindow()
        super.onDestroy()
    }

    private fun channel() {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "按鈕面板", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
    }

    private fun ongoing(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, PanelService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle("按鈕面板顯示中")
            .setContentText("點按鈕執行綁定的動作")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "關閉面板", stop).build())
            .build()
    }

    companion object {
        private const val TAG = "PanelService"
        private const val CHANNEL = "button_panel"
        private const val ONGOING_ID = 7402
        const val ACTION_STOP = "tw.hoonsor.voicehub.panel.STOP"
        const val ACTION_REFRESH = "tw.hoonsor.voicehub.panel.REFRESH"
    }
}

/**
 * 浮動視窗本體：TYPE_APPLICATION_OVERLAY、不搶焦點，內容是 [PanelView]。
 * 位置、頁碼、群組存在 SharedPreferences "panel_state"。所有方法都必須在主執行緒呼叫。
 */
internal class PanelWindow(val context: Context) : PanelView.Host {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val prefs = context.getSharedPreferences("panel_state", Context.MODE_PRIVATE)
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).roundToInt()

    private val marginPx = dp(4f)
    private val defaultTopPx = dp(48f)

    private var view: PanelView? = null
    private var lp: WindowManager.LayoutParams? = null

    private val configCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            // 轉向後螢幕大小變了，重新夾回螢幕內
            view?.post { reclamp(save = false) }
        }

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = Unit
    }

    private val layoutListener = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
        // 換群組或設定改了面板尺寸會變，變了就重新夾回螢幕內
        if (r - l != or - ol || b - t != ob - ot) reclamp(save = false)
    }

    /** 加到畫面上；回傳是否成功 */
    fun show(): Boolean {
        if (view != null) return true
        val v = PanelView(context, this)
        val cfg = PanelConfig.parse(Graph.settings.panelConfig)
        val group = PanelLogic.resolveGroup(
            saved = if (prefs.contains(K_GROUP)) prefs.getString(K_GROUP, "") else null,
            lastLayoutGroup = if (prefs.contains(K_LAYOUT_GROUP)) prefs.getString(K_LAYOUT_GROUP, "") else null,
            layoutGroup = cfg.layout.group,
            groups = cfg.groups(),
        )
        v.bind(cfg, prefs.getInt(K_PAGE, 0), group)
        saveState(v.page, v.group, cfg.layout.group)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "VoiceHubPanel"
        }
        // 先量尺寸算出位置（預設：螢幕上方置中）
        v.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val (sw, sh) = screenSize()
        val pos = if (prefs.contains(K_X) && prefs.contains(K_Y)) {
            PanelLogic.clamp(prefs.getInt(K_X, 0), prefs.getInt(K_Y, 0), v.measuredWidth, v.measuredHeight, sw, sh, marginPx)
        } else {
            PanelLogic.defaultPos(v.measuredWidth, v.measuredHeight, sw, sh, defaultTopPx, marginPx)
        }
        params.x = pos.x
        params.y = pos.y
        return try {
            wm.addView(v, params)
            view = v
            lp = params
            v.addOnLayoutChangeListener(layoutListener)
            context.registerComponentCallbacks(configCallbacks)
            true
        } catch (e: Exception) {
            Log.w("PanelWindow", "addView failed", e)
            false
        }
    }

    /** 重讀設定並重畫（保留目前頁碼與群組，群組被刪就退回） */
    fun reload() {
        val v = view ?: return
        val cfg = PanelConfig.parse(Graph.settings.panelConfig)
        val group = PanelLogic.resolveGroup(v.group, prefs.getString(K_LAYOUT_GROUP, ""), cfg.layout.group, cfg.groups())
        v.bind(cfg, v.page, group)
        saveState(v.page, v.group, cfg.layout.group)
    }

    fun remove() {
        val v = view ?: return
        view = null
        lp = null
        runCatching { context.unregisterComponentCallbacks(configCallbacks) }
        v.removeOnLayoutChangeListener(layoutListener)
        v.release()
        runCatching { wm.removeViewImmediate(v) }.onFailure { Log.w("PanelWindow", "removeView failed", it) }
    }

    // ── PanelView.Host ──

    override fun position(): PanelLogic.Pos = lp?.let { PanelLogic.Pos(it.x, it.y) } ?: PanelLogic.Pos(0, 0)

    override fun moveTo(x: Int, y: Int) {
        val v = view ?: return
        val p = lp ?: return
        val (sw, sh) = screenSize()
        val pos = PanelLogic.clamp(x, y, v.width, v.height, sw, sh, marginPx)
        if (pos.x == p.x && pos.y == p.y) return
        p.x = pos.x
        p.y = pos.y
        runCatching { wm.updateViewLayout(v, p) }
    }

    override fun dragEnd() {
        val p = lp ?: return
        prefs.edit().putInt(K_X, p.x).putInt(K_Y, p.y).apply()
    }

    override fun stateChanged(page: Int, group: String) {
        prefs.edit().putInt(K_PAGE, page).putString(K_GROUP, group).apply()
    }

    override fun close() = PanelControl.stop(context)

    override fun layoutChanged(sizeDp: Int, cols: Int, rows: Int) {
        val s = Graph.settings
        val cfg = PanelConfig.parse(s.panelConfig)
        s.panelConfig = cfg.copy(layout = cfg.layout.copy(sizeDp = sizeDp, cols = cols.coerceIn(1, PanelLayout.MAX), rows = rows.coerceIn(1, PanelLayout.MAX))).toJson().toString()
        // 設定頁開著時跟著更新，避免之後存檔把大小蓋回去
        PanelControl.externalEdits.value++
        reclamp(save = true)
    }

    // ── 內部 ──

    private fun saveState(page: Int, group: String, layoutGroup: String) {
        prefs.edit().putInt(K_PAGE, page).putString(K_GROUP, group).putString(K_LAYOUT_GROUP, layoutGroup).apply()
    }

    private fun reclamp(save: Boolean) {
        val v = view ?: return
        val p = lp ?: return
        moveTo(p.x, p.y)
        if (save) dragEnd()
        v.invalidate()
    }

    private fun screenSize(): Pair<Int, Int> {
        val b = wm.currentWindowMetrics.bounds
        return b.width() to b.height()
    }

    companion object {
        private const val K_X = "x"
        private const val K_Y = "y"
        private const val K_PAGE = "page"
        private const val K_GROUP = "group"
        /** 上次套用的「面板只顯示群組」設定，用來判斷設定頁有沒有改過 */
        private const val K_LAYOUT_GROUP = "layoutGroup"
    }
}
