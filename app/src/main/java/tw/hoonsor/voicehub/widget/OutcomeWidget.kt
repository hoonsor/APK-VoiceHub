package tw.hoonsor.voicehub.widget

import android.annotation.TargetApi
import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Browser
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import tw.hoonsor.log.HLog
import tw.hoonsor.voicehub.Graph
import tw.hoonsor.voicehub.R
import tw.hoonsor.voicehub.bridge.SessionBridgeClient
import tw.hoonsor.voicehub.share.OutcomeWidgetModel
import tw.hoonsor.voicehub.share.OutcomeWidgetModel.Tone
import java.time.ZoneId

/**
 * 桌面小工具「分享成果」（F49）：一列是倬分享的一件，下面標各專案做到哪；點了開成果網頁的那一件。
 * 縮到約 2 格寬就只剩「幾件等你決定」。整理與文字在 share/OutcomeWidgetModel（純邏輯）。
 *
 * 更新時機：系統每 30 分鐘、倬按重新整理、分享送出成功後。連不到電腦 A 就照上次的顯示，時間變琥珀色。
 * 只支援 Android 12 以上（Manifest 用 bool/outcome_widget 控制）：Android 11 的清單要走另一套服務，沒有裝置可以驗。
 */
object OutcomeWidgets {
    const val ACTION_REFRESH = "tw.hoonsor.voicehub.widget.OUTCOME_REFRESH"
    private const val PREFS = "outcome_widget"
    private const val KEY = "snapshot"
    /** 廣播裡約 10 秒上限：連線、讀取各 4 秒（電腦端平常 0.1 秒內回） */
    private const val TIMEOUT_MS = 4_000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun load(ctx: Context) = OutcomeWidgetModel.decode(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null))

    private fun ids(ctx: Context): IntArray =
        AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx, OutcomeWidgetProvider::class.java))

    /** 讓桌面跳出「加到桌面」的確認；桌面不支援回 false */
    fun requestPin(ctx: Context): Boolean {
        val mgr = AppWidgetManager.getInstance(ctx)
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && mgr.isRequestPinAppWidgetSupported &&
            runCatching { mgr.requestPinAppWidget(ComponentName(ctx, OutcomeWidgetProvider::class.java), null, null) }.getOrDefault(false)
    }

    /** 連線更新並重畫；桌面上沒有這個小工具就不連線 */
    fun refresh(ctx: Context, why: String, onDone: () -> Unit = {}) {
        val app = ctx.applicationContext
        if (ids(app).isEmpty()) return onDone()
        redraw(app, refreshing = true)
        scope.launch {
            try {
                val client = SessionBridgeClient({ Graph.settings.inboxBaseUrl }, onLog = { HLog.i("成果小工具", it) })
                val raw = client.getRaw("/api/outcomes", "OUTCOMES", TIMEOUT_MS)
                val s = synchronized(this@OutcomeWidgets) {
                    OutcomeWidgetModel.onResponse(load(app), raw, System.currentTimeMillis()).also {
                        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, OutcomeWidgetModel.encode(it)).commit()
                    }
                }
                HLog.i("成果小工具", "更新（$why）：${s.failure ?: "成功"}，${s.rows.size} 列、等你 ${s.waiting}")
            } catch (e: Exception) {
                HLog.w("成果小工具", "更新出錯 ${e.javaClass.simpleName}")
            } finally {
                redraw(app)
                onDone()
            }
        }
    }

    /** 依目前存的資料重畫 */
    fun redraw(ctx: Context, refreshing: Boolean = false) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val app = ctx.applicationContext
        val mgr = AppWidgetManager.getInstance(app)
        val s = load(app)
        for (id in ids(app)) {
            val w = widthDp(app, mgr, id)
            val h = OutcomeWidgetModel.header(s, System.currentTimeMillis(), ZoneId.systemDefault(), w, refreshing)
            val v = if (OutcomeWidgetModel.isCompact(w)) compact(app, s, h) else full(app, s, h, w)
            v.setTextViewText(R.id.outcome_status, h.status)
            v.setOnClickPendingIntent(
                R.id.outcome_refresh,
                PendingIntent.getBroadcast(
                    app, 12, Intent(app, OutcomeWidgetProvider::class.java).setAction(ACTION_REFRESH),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            mgr.updateAppWidget(id, v)
        }
    }

    private fun compact(app: Context, s: OutcomeWidgetModel.Snapshot, h: OutcomeWidgetModel.Header) =
        RemoteViews(app.packageName, R.layout.widget_outcome_small).apply {
            setTextViewText(R.id.outcome_count, if (s.fetchedAtMs > 0) s.waiting.toString() else "–")
            setTextViewText(R.id.outcome_sub, "這週完成 ${s.doneThisWeek} 項")
            setViewVisibility(R.id.outcome_sub, if (s.fetchedAtMs > 0) View.VISIBLE else View.GONE)
            if (s.fetchedAtMs <= 0) setTextViewText(R.id.outcome_label, s.failure ?: "正在讀取…")
            // 珊瑚色底是「有事要處理」的訊號；沒有等倬的事就換回深底
            val hot = !h.calm
            setInt(R.id.outcome_root, "setBackgroundResource", if (hot) R.drawable.outcome_bg_hot else R.drawable.outcome_bg)
            val ink = app.getColor(if (hot) R.color.outcome_hot_ink else R.color.outcome_text)
            listOf(R.id.outcome_count, R.id.outcome_label, R.id.outcome_sub, R.id.outcome_status).forEach { setTextColor(it, ink) }
            setInt(R.id.outcome_refresh, "setColorFilter", ink)
            setOnClickPendingIntent(R.id.outcome_root, openPage(app))
        }

    @TargetApi(Build.VERSION_CODES.S)
    private fun full(app: Context, s: OutcomeWidgetModel.Snapshot, h: OutcomeWidgetModel.Header, width: Int) =
        RemoteViews(app.packageName, R.layout.widget_outcome).apply {
            setTextViewText(R.id.outcome_count, h.count)
            setTextColor(R.id.outcome_count, app.getColor(if (h.calm) R.color.outcome_text else R.color.outcome_wait))
            setTextViewText(R.id.outcome_sub, h.sub)
            setTextColor(R.id.outcome_status, app.getColor(if (h.warn) R.color.outcome_done else R.color.outcome_soft))
            setOnClickPendingIntent(R.id.outcome_header, openPage(app))

            val empty = OutcomeWidgetModel.emptyText(s)
            setViewVisibility(R.id.outcome_list, if (empty == null) View.VISIBLE else View.GONE)
            setViewVisibility(R.id.outcome_empty, if (empty == null) View.GONE else View.VISIBLE)
            setTextViewText(R.id.outcome_empty, empty ?: "")
            setOnClickPendingIntent(R.id.outcome_empty, openPage(app))

            val items = RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(2)
            s.rows.forEach { items.addItem(it.id.hashCode().toLong(), row(app, it, OutcomeWidgetModel.chipsPerRow(width))) }
            if (s.total > s.rows.size) {
                items.addItem(Long.MAX_VALUE, RemoteViews(app.packageName, R.layout.widget_outcome_more).apply {
                    setTextViewText(R.id.outcome_more, "看全部 ${s.total} 件")
                    setOnClickFillInIntent(R.id.outcome_more, Intent())
                })
            }
            setRemoteAdapter(R.id.outcome_list, items.build())
            // 每一列自己的編號由 fillInIntent 帶進來，所以樣板要 MUTABLE；目標是寫死的 Activity，別的 APP 改不了去向
            setPendingIntentTemplate(
                R.id.outcome_list,
                PendingIntent.getActivity(app, 11, openIntent(app), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE),
            )
        }

    private val CHIPS = intArrayOf(R.id.outcome_chip1, R.id.outcome_chip2, R.id.outcome_chip3)

    private fun row(app: Context, r: OutcomeWidgetModel.Row, max: Int) = RemoteViews(app.packageName, R.layout.widget_outcome_row).apply {
        setTextViewText(R.id.outcome_title, r.title)
        val (shown, rest) = OutcomeWidgetModel.fit(r.chips, max)
        CHIPS.forEachIndexed { i, view ->
            val c = shown.getOrNull(i)
            setViewVisibility(view, if (c == null) View.GONE else View.VISIBLE)
            if (c != null) {
                setTextViewText(view, c.text)
                val (bg, ink) = when (c.tone) {
                    Tone.WAIT, Tone.FAIL -> R.drawable.outcome_chip_wait to R.color.outcome_wait_ink
                    Tone.DONE -> R.drawable.outcome_chip_done to R.color.outcome_done
                    Tone.WORKING, Tone.QUIET -> R.drawable.outcome_chip_quiet to R.color.outcome_quiet_ink
                }
                setInt(view, "setBackgroundResource", bg)
                setTextColor(view, app.getColor(ink))
            }
        }
        setTextViewText(R.id.outcome_rest, "＋$rest")
        setViewVisibility(R.id.outcome_rest, if (rest > 0) View.VISIBLE else View.GONE)
        setOnClickFillInIntent(R.id.outcome_row, Intent().putExtra(OutcomeOpenActivity.EXTRA_ID, r.id))
    }

    private fun openIntent(app: Context) = Intent(app, OutcomeOpenActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    private fun openPage(app: Context) = PendingIntent.getActivity(app, 13, openIntent(app), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** 直向時的寬度（桌面回報的尺寸裡最窄的）；沒回報或不合理（比螢幕寬）回 0 */
    internal fun widthDp(ctx: Context, mgr: AppWidgetManager, id: Int): Int {
        val o = mgr.getAppWidgetOptions(id) ?: return 0
        @Suppress("DEPRECATION")
        val sizes = o.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES)
        val w = sizes?.minOfOrNull { it.width }?.toInt()?.takeIf { it > 0 } ?: o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
        val screen = ctx.resources.configuration.screenWidthDp
        return if (screen in 1 until w) 0 else w
    }
}

class OutcomeWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) = refresh(context, "定時")

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == OutcomeWidgets.ACTION_REFRESH) refresh(context, "手動")
    }

    private fun refresh(context: Context, why: String) {
        val pending = goAsync()
        OutcomeWidgets.refresh(context, why) { pending.finish() }
    }

    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle?) =
        OutcomeWidgets.redraw(context)

    override fun onEnabled(context: Context) = HLog.i("成果小工具", "放上桌面")
    override fun onDisabled(context: Context) = HLog.i("成果小工具", "桌面上已經沒有了")
}

/**
 * 小工具的跳板：沒有畫面，用瀏覽器開成果網頁就結束。
 * 需要它是因為 Android 14 起不准把「沒指定目標 APP」的 Intent 做成可以帶編號的 PendingIntent。
 */
class OutcomeOpenActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(EXTRA_ID)
        HLog.i("成果小工具", "打開 ${id ?: "整頁"}")
        val url = OutcomeWidgetModel.pageUrl(Graph.settings.inboxBaseUrl, id)
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(Browser.EXTRA_APPLICATION_ID, packageName) // 瀏覽器會重複用同一個分頁，不會越開越多
        runCatching { startActivity(view) }.onFailure {
            HLog.w("成果小工具", "開不了網頁 ${it.javaClass.simpleName}")
            Toast.makeText(this, "手機上沒有可以開網頁的 APP", Toast.LENGTH_LONG).show()
        }
        finish()
    }

    companion object { const val EXTRA_ID = "id" }
}
