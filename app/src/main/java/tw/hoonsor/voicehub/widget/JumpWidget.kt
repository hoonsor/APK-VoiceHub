package tw.hoonsor.voicehub.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import tw.hoonsor.log.HLog
import tw.hoonsor.voicehub.bridge.ClaudeLink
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
        val empty = JumpWidgetModel.emptyText(s)
        // 最上面那一行是第一個區塊的標題；還沒有按鈕時先寫 Claude（目前唯一的來源）
        val first = JumpWidgetModel.sections(s.buttons).firstOrNull()?.source ?: SessionJump.SOURCE_CLAUDE
        for (id in all) {
            val v = RemoteViews(app.packageName, R.layout.widget_jump)
            val header = JumpWidgetModel.header(
                s, System.currentTimeMillis(), ZoneId.systemDefault(), refreshing, compact = columns(app, id) <= 2,
            )
            bindSource(app, v, first)
            v.setTextViewText(R.id.widget_status, header.text)
            v.setTextColor(R.id.widget_status, app.getColor(if (header.warn) R.color.widget_amber else R.color.widget_text_soft))
            v.setTextViewText(R.id.widget_empty, empty ?: "")
            v.setViewVisibility(R.id.widget_empty, if (empty == null) View.GONE else View.VISIBLE)
            v.setViewVisibility(R.id.widget_list, if (empty == null) View.VISIBLE else View.GONE)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Android 12 以上：按鈕直接放進這次更新（不經 RemoteViewsService）。
                // 在 API 37 的模擬器上，舊式的服務根本沒被連上，整個更新都不會套用（2026-12-27 實測）
                val items = RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(2)
                lineViews(app, id, s).forEach { (itemId, view) -> items.addItem(itemId, view) }
                v.setRemoteAdapter(R.id.widget_list, items.build())
            } else {
                // Android 11：每個小工具一個 adapter（data 帶小工具編號，欄數才算得對）
                val svc = Intent(app, JumpWidgetService::class.java).setData(Uri.parse("voicehub://jump-widget/$id"))
                @Suppress("DEPRECATION")
                v.setRemoteAdapter(R.id.widget_list, svc)
            }
            // 按鈕：樣板 PendingIntent＋每顆按鈕自己的暱稱與 id（fillInIntent 要求 MUTABLE）
            val open = Intent(app, JumpOpenActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            v.setPendingIntentTemplate(
                R.id.widget_list,
                PendingIntent.getActivity(app, 1, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE),
            )
            // 點來源名稱、時間或空白說明：開跳轉畫面（可以打字找、看每個對話的狀態）
            val jump = PendingIntent.getActivity(
                app, 3, Intent(app, JumpActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            v.setOnClickPendingIntent(R.id.widget_source, jump)
            v.setOnClickPendingIntent(R.id.widget_status, jump)
            v.setOnClickPendingIntent(R.id.widget_empty, jump)
            // 重新整理
            val refresh = Intent(app, JumpWidgetProvider::class.java).setAction(ACTION_REFRESH)
            v.setOnClickPendingIntent(
                R.id.widget_refresh,
                PendingIntent.getBroadcast(app, 2, refresh, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
            )
            mgr.updateAppWidget(id, v)
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            @Suppress("DEPRECATION")
            mgr.notifyAppWidgetViewDataChanged(all, R.id.widget_list)
        }
    }

    /**
     * 來源 → 手機上對應的 APP。圖示用那個 APP 自己的圖示（官方的；repo 裡不放商標圖檔）。
     * 新增來源（例如 Antigravity）：在這裡加一行套件名稱，[JumpWidgetModel.sourceName] 加一行名稱。
     */
    private fun sourcePackage(source: String): String? = when (source) {
        SessionJump.SOURCE_CLAUDE -> ClaudeLink.PACKAGE
        else -> null
    }

    /** 那個 APP 的圖示轉成小張點陣圖；沒裝（或讀不到）回 null，標題列就只寫名稱 */
    private fun sourceIcon(ctx: Context, source: String): Bitmap? {
        val pkg = sourcePackage(source) ?: return null
        return runCatching {
            val d = ctx.packageManager.getApplicationIcon(pkg)
            val px = (ICON_DP * ctx.resources.displayMetrics.density).toInt().coerceIn(24, 192)
            Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888).also { bmp ->
                d.setBounds(0, 0, px, px)
                d.draw(Canvas(bmp))
            }
        }.getOrNull()
    }
    private const val ICON_DP = 20

    /** 填區塊標題：圖示＋來源名稱（最上面那一行與清單裡的標題列共用同樣的 id） */
    private fun bindSource(ctx: Context, v: RemoteViews, source: String) {
        val icon = sourceIcon(ctx, source)
        v.setViewVisibility(R.id.widget_source_icon, if (icon == null) View.GONE else View.VISIBLE)
        if (icon != null) v.setImageViewBitmap(R.id.widget_source_icon, icon)
        v.setTextViewText(R.id.widget_source_name, JumpWidgetModel.sourceName(source))
    }

    /**
     * 這個小工具現在有幾欄（照桌面回報的寬度）。
     * Android 12 以上先看桌面給的實際尺寸清單（直向是最窄的那個）；沒有才看最小寬度。
     * 回報的寬度不會比螢幕寬，超過就當成沒給。
     */
    private fun columns(ctx: Context, widgetId: Int): Int {
        val screen = ctx.resources.configuration.screenWidthDp
        val w = runCatching {
            val o = AppWidgetManager.getInstance(ctx).getAppWidgetOptions(widgetId)
            val sizes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                @Suppress("DEPRECATION")
                o.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES)
            } else null
            val fromSizes = sizes?.minOfOrNull { it.width }?.toInt() ?: 0
            val min = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
            if (fromSizes > 0) fromSizes else min
        }.getOrDefault(0)
        return JumpWidgetModel.columns(if (screen > 0 && w > screen) 0 else w)
    }

    /** 清單的每一列（穩定編號＋畫面）：區塊標題或一排按鈕 */
    fun lineViews(ctx: Context, widgetId: Int, s: JumpWidgetModel.Snapshot): List<Pair<Long, RemoteViews>> {
        val n = columns(ctx, widgetId)
        return JumpWidgetModel.lines(s.buttons, n).map { line ->
            when (line) {
                is JumpWidgetModel.Line.Title ->
                    "title:${line.source}".hashCode().toLong() to
                        RemoteViews(ctx.packageName, R.layout.widget_jump_section).also { bindSource(ctx, it, line.source) }
                is JumpWidgetModel.Line.Buttons ->
                    line.buttons.first().id.hashCode().toLong() to RemoteViews(ctx.packageName, R.layout.widget_jump_row).apply {
                        // 桌面會把新內容套在舊的那一列上：不先清空，按鈕會越加越多（2026-12-27 實測）
                        removeAllViews(R.id.widget_row)
                        line.buttons.forEach { addView(R.id.widget_row, buttonView(ctx, it)) }
                        // 最後一排補空格，按鈕寬度才跟上面一樣
                        repeat(n - line.buttons.size) { addView(R.id.widget_row, RemoteViews(ctx.packageName, R.layout.widget_jump_blank)) }
                    }
            }
        }
    }

    /** 一顆暱稱按鈕；點了把暱稱與 id 帶給 [JumpOpenActivity] */
    private fun buttonView(ctx: Context, b: JumpWidgetModel.Button): RemoteViews =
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
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        Factory(applicationContext, intent.data?.lastPathSegment?.toIntOrNull() ?: 0)

    private class Factory(private val ctx: Context, private val widgetId: Int) : RemoteViewsFactory {
        private var lines: List<Pair<Long, RemoteViews>> = emptyList()

        override fun onCreate() = Unit
        override fun onDataSetChanged() {
            lines = JumpWidgets.lineViews(ctx, widgetId, JumpWidgets.load(ctx))
        }
        override fun onDestroy() = Unit
        override fun getCount(): Int = lines.size
        override fun getViewAt(position: Int): RemoteViews? = lines.getOrNull(position)?.second
        override fun getLoadingView(): RemoteViews? = null
        override fun getViewTypeCount(): Int = 2
        override fun getItemId(position: Int): Long = lines.getOrNull(position)?.first ?: position.toLong()
        override fun hasStableIds(): Boolean = true
    }
}
