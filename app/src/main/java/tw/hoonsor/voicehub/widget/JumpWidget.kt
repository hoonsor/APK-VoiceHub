package tw.hoonsor.voicehub.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import tw.hoonsor.log.HLog
import tw.hoonsor.voicehub.Graph
import tw.hoonsor.voicehub.R
import tw.hoonsor.voicehub.bridge.JumpWidgetModel
import tw.hoonsor.voicehub.bridge.SessionBridgeClient
import tw.hoonsor.voicehub.bridge.SessionJump
import tw.hoonsor.voicehub.ui.JumpActivity
import java.time.ZoneId

/**
 * 桌面小工具「暱稱按鈕」（F48，docs/SESSION_JUMP.md 步驟 2）：一顆按鈕一個暱稱，點了就開那個 Claude 對話。
 * 只列有暱稱、而且電腦上的程式在跑的對話（手機只開得了有 Remote Control 的）。挑選與文字在 bridge/JumpWidgetModel（純邏輯）。
 *
 * 更新時機：系統每 30 分鐘、倬按右上角重新整理、打開跳轉畫面讀到清單時。
 * 連不到電腦 A 就照上次的清單顯示，標題列用琥珀色寫「連不到電腦 A · hh:mm 的清單」。
 */
object JumpWidgets {
    const val ACTION_REFRESH = "tw.hoonsor.voicehub.widget.REFRESH"
    private const val PREFS = "jump_widget"
    private const val KEY = "snapshot"
    /** 更新在廣播裡做（前景廣播約 10 秒上限）：連線、讀取各 4 秒 */
    private const val TIMEOUT_MS = 4_000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun load(ctx: Context): JumpWidgetModel.Snapshot =
        JumpWidgetModel.decode(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null))

    @Synchronized
    private fun update(ctx: Context, change: (JumpWidgetModel.Snapshot) -> JumpWidgetModel.Snapshot): JumpWidgetModel.Snapshot {
        val next = change(load(ctx))
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, JumpWidgetModel.encode(next)).commit()
        return next
    }

    private fun ids(ctx: Context): IntArray =
        AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx, JumpWidgetProvider::class.java))

    fun hasWidgets(ctx: Context): Boolean = ids(ctx).isNotEmpty()

    /** 跳轉畫面讀到清單：順便讓小工具也更新（不另外連線） */
    fun onListLoaded(ctx: Context, items: List<SessionJump.Item>) {
        val app = ctx.applicationContext
        if (!hasWidgets(app)) return
        update(app) { JumpWidgetModel.onList(it, items, System.currentTimeMillis()) }
        redraw(app)
    }

    /** 點了才發現手機開不了：拿掉那顆按鈕 */
    fun onNoRemote(ctx: Context, id: String) {
        val app = ctx.applicationContext
        update(app) { JumpWidgetModel.block(it, id, System.currentTimeMillis()) }
        redraw(app)
    }

    /** 連線更新一次；[manual]＝倬自己按的（順便把「手機開不了」的記號清掉，重新列出來） */
    suspend fun refresh(ctx: Context, manual: Boolean) {
        val app = ctx.applicationContext
        val client = SessionBridgeClient({ Graph.settings.bridgeBaseUrl }, onLog = { HLog.i("小工具", it) })
        val r = SessionJump.parseList(client.getRaw("/voice-list", "WIDGET_LIST", TIMEOUT_MS))
        val now = System.currentTimeMillis()
        val s = update(app) { old ->
            when (r) {
                is SessionJump.ListResult.Ok -> JumpWidgetModel.onList(if (manual) JumpWidgetModel.clearBlocks(old) else old, r.items, now)
                is SessionJump.ListResult.Failed -> JumpWidgetModel.onFailure(old, r.notice.failure)
            }
        }
        HLog.i("小工具", "更新${if (manual) "（手動）" else ""}：${s.failure ?: "成功"}，${s.buttons.size} 顆按鈕")
    }

    /** 在廣播裡更新：先畫「更新中」，連完再畫結果 */
    fun refreshFromBroadcast(ctx: Context, pending: android.content.BroadcastReceiver.PendingResult, manual: Boolean) {
        val app = ctx.applicationContext
        redraw(app, refreshing = true)
        scope.launch {
            try {
                refresh(app, manual)
            } catch (e: Exception) {
                HLog.w("小工具", "更新出錯 ${e.javaClass.simpleName}")
            } finally {
                redraw(app)
                pending.finish()
            }
        }
    }

    /** 依目前存的清單重畫所有小工具 */
    fun redraw(ctx: Context, refreshing: Boolean = false) {
        val app = ctx.applicationContext
        val mgr = AppWidgetManager.getInstance(app)
        val all = ids(app)
        if (all.isEmpty()) return
        val s = load(app)
        val header = JumpWidgetModel.header(s, System.currentTimeMillis(), ZoneId.systemDefault(), refreshing)
        val empty = JumpWidgetModel.emptyText(s)
        for (id in all) {
            val v = RemoteViews(app.packageName, R.layout.widget_jump)
            v.setTextViewText(R.id.widget_status, header.text)
            v.setTextColor(R.id.widget_status, app.getColor(if (header.warn) R.color.widget_amber else R.color.widget_text_soft))
            v.setTextViewText(R.id.widget_empty, empty ?: "")
            v.setViewVisibility(R.id.widget_empty, if (empty == null) View.GONE else View.VISIBLE)
            v.setViewVisibility(R.id.widget_grid, if (empty == null) View.VISIBLE else View.GONE)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Android 12 以上：按鈕直接放進這次更新（不經 RemoteViewsService）。
                // 在 API 37 的模擬器上，舊式的服務根本沒被連上，整個更新都不會套用（2026-12-27 實測）
                val items = RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(1)
                s.buttons.forEach { items.addItem(it.id.hashCode().toLong(), buttonView(app, it)) }
                v.setRemoteAdapter(R.id.widget_grid, items.build())
            } else {
                // Android 11：每個小工具一個 adapter（data 不同，系統才不會共用）
                val svc = Intent(app, JumpWidgetService::class.java).setData(Uri.parse("voicehub://jump-widget/$id"))
                @Suppress("DEPRECATION")
                v.setRemoteAdapter(R.id.widget_grid, svc)
            }
            // 按鈕：樣板 PendingIntent＋每顆按鈕自己的暱稱與 id（fillInIntent 要求 MUTABLE）
            val open = Intent(app, JumpOpenActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            v.setPendingIntentTemplate(
                R.id.widget_grid,
                PendingIntent.getActivity(app, 1, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE),
            )
            // 重新整理
            val refresh = Intent(app, JumpWidgetProvider::class.java).setAction(ACTION_REFRESH)
            v.setOnClickPendingIntent(
                R.id.widget_refresh,
                PendingIntent.getBroadcast(app, 2, refresh, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
            )
            // 點狀態列或空白說明：開跳轉畫面（可以打字找、看每個對話的狀態）
            val jump = PendingIntent.getActivity(
                app, 3, Intent(app, JumpActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            v.setOnClickPendingIntent(R.id.widget_status, jump)
            v.setOnClickPendingIntent(R.id.widget_empty, jump)
            mgr.updateAppWidget(id, v)
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            @Suppress("DEPRECATION")
            mgr.notifyAppWidgetViewDataChanged(all, R.id.widget_grid)
        }
    }

    /** 一顆暱稱按鈕；點了把暱稱與 id 帶給 [JumpOpenActivity] */
    fun buttonView(ctx: Context, b: JumpWidgetModel.Button): RemoteViews =
        RemoteViews(ctx.packageName, R.layout.widget_jump_item).apply {
            setTextViewText(R.id.widget_btn, b.alias)
            setOnClickFillInIntent(
                R.id.widget_btn,
                Intent().putExtra(JumpOpenActivity.EXTRA_ID, b.id).putExtra(JumpOpenActivity.EXTRA_ALIAS, b.alias),
            )
        }
}

class JumpWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        // 放上桌面、系統每 30 分鐘、APP 更新後都會進來
        JumpWidgets.refreshFromBroadcast(context, goAsync(), manual = false)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == JumpWidgets.ACTION_REFRESH) JumpWidgets.refreshFromBroadcast(context, goAsync(), manual = true)
    }

    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: android.os.Bundle?) {
        JumpWidgets.redraw(context)
    }

    override fun onEnabled(context: Context) = HLog.i("小工具", "第一個小工具放上桌面")
    override fun onDisabled(context: Context) = HLog.i("小工具", "桌面上已經沒有小工具")
}

/** 暱稱按鈕的清單，只有 Android 11 用（系統在背景執行緒呼叫）；Android 12 以上按鈕直接放在更新裡 */
class JumpWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory = Factory(applicationContext)

    private class Factory(private val ctx: Context) : RemoteViewsFactory {
        private var buttons: List<JumpWidgetModel.Button> = emptyList()

        override fun onCreate() = Unit
        override fun onDataSetChanged() {
            buttons = JumpWidgets.load(ctx).buttons
        }
        override fun onDestroy() = Unit
        override fun getCount(): Int = buttons.size
        override fun getViewAt(position: Int): RemoteViews? {
            val b = buttons.getOrNull(position) ?: return null
            return JumpWidgets.buttonView(ctx, b)
        }
        override fun getLoadingView(): RemoteViews? = null
        override fun getViewTypeCount(): Int = 1
        override fun getItemId(position: Int): Long = buttons.getOrNull(position)?.id?.hashCode()?.toLong() ?: position.toLong()
        override fun hasStableIds(): Boolean = true
    }
}
