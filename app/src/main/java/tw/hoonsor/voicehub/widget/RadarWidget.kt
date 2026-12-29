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
import tw.hoonsor.voicehub.share.RadarWidgetModel
import tw.hoonsor.voicehub.share.RadarWidgetModel.Kind
import java.time.ZoneId

/**
 * 桌面小工具「新知雷達」（F51）：27 號網站最新一批新知，加上 Podcast 做到哪；點一則開網頁。
 * 外框、標題列、更新時機跟「分享成果」同一套（共用 widget_outcome 版面），只有一列的內容不同。
 */
object RadarWidgets {
    const val ACTION_REFRESH = "tw.hoonsor.voicehub.widget.RADAR_REFRESH"
    private const val TAG = "新知小工具"
    private const val PREFS = "radar_widget"
    private const val KEY = "snapshot"
    /** 電腦端最多等 Supabase 6 秒，廣播約 10 秒上限 */
    private const val TIMEOUT_MS = 8_000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun load(ctx: Context) = RadarWidgetModel.decode(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null))
    private fun component(ctx: Context) = ComponentName(ctx, RadarWidgetProvider::class.java)
    private fun ids(ctx: Context): IntArray = AppWidgetManager.getInstance(ctx).getAppWidgetIds(component(ctx))

    /** 讓桌面跳出「加到桌面」的確認；桌面不支援回 false */
    fun requestPin(ctx: Context): Boolean {
        val mgr = AppWidgetManager.getInstance(ctx)
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && mgr.isRequestPinAppWidgetSupported &&
            runCatching { mgr.requestPinAppWidget(component(ctx), null, null) }.getOrDefault(false)
    }

    /** 連線更新並重畫；桌面上沒有這個小工具就不連線 */
    fun refresh(ctx: Context, why: String, onDone: () -> Unit = {}) {
        val app = ctx.applicationContext
        if (ids(app).isEmpty()) return onDone()
        redraw(app, refreshing = true)
        scope.launch {
            try {
                val raw = SessionBridgeClient({ Graph.settings.bridgeBaseUrl }, onLog = { HLog.i(TAG, it) }).getRaw("/radar/widget", "RADAR", TIMEOUT_MS)
                val s = synchronized(this@RadarWidgets) {
                    RadarWidgetModel.onResponse(load(app), raw, System.currentTimeMillis()).also {
                        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, RadarWidgetModel.encode(it)).commit()
                    }
                }
                HLog.i(TAG, "更新（$why）：${s.failure ?: "成功"}，${s.rows.size} 列")
            } catch (e: Exception) {
                HLog.w(TAG, "更新出錯 ${e.javaClass.simpleName}")
            } finally {
                redraw(app)
                onDone()
            }
        }
    }

    fun redraw(ctx: Context, refreshing: Boolean = false) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val app = ctx.applicationContext
        val mgr = AppWidgetManager.getInstance(app)
        val s = load(app)
        for (id in ids(app)) {
            val w = OutcomeWidgets.widthDp(app, mgr, id)
            val h = RadarWidgetModel.header(s, System.currentTimeMillis(), ZoneId.systemDefault(), w, refreshing)
            val v = if (OutcomeWidgetModel.isCompact(w)) compact(app, s, h) else full(app, s, h)
            v.setTextViewText(R.id.outcome_status, h.status)
            v.setOnClickPendingIntent(
                R.id.outcome_refresh,
                PendingIntent.getBroadcast(
                    app, 22, Intent(app, RadarWidgetProvider::class.java).setAction(ACTION_REFRESH),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            mgr.updateAppWidget(id, v)
        }
    }

    private fun compact(app: Context, s: RadarWidgetModel.Snapshot, h: OutcomeWidgetModel.Header) =
        RemoteViews(app.packageName, R.layout.widget_outcome_small).apply {
            val ready = s.fetchedAtMs > 0
            setTextViewText(R.id.outcome_count, if (ready) s.recommended.toString() else "–")
            setTextViewText(R.id.outcome_label, if (ready) app.getString(R.string.radar_small_label) else s.failure ?: "正在讀取…")
            setTextViewText(R.id.outcome_sub, h.count)
            setViewVisibility(R.id.outcome_sub, if (ready) View.VISIBLE else View.GONE)
            setOnClickPendingIntent(R.id.outcome_root, openSite(app))
        }

    @TargetApi(Build.VERSION_CODES.S)
    private fun full(app: Context, s: RadarWidgetModel.Snapshot, h: OutcomeWidgetModel.Header) =
        RemoteViews(app.packageName, R.layout.widget_outcome).apply {
            setTextViewText(R.id.outcome_count, h.count)
            setTextViewText(R.id.outcome_sub, h.sub)
            setTextColor(R.id.outcome_status, app.getColor(if (h.warn) R.color.outcome_done else R.color.outcome_soft))
            setOnClickPendingIntent(R.id.outcome_header, openSite(app))

            val empty = RadarWidgetModel.emptyText(s)
            setViewVisibility(R.id.outcome_list, if (empty == null) View.VISIBLE else View.GONE)
            setViewVisibility(R.id.outcome_empty, if (empty == null) View.GONE else View.VISIBLE)
            setTextViewText(R.id.outcome_empty, empty ?: "")
            setOnClickPendingIntent(R.id.outcome_empty, openSite(app))

            val items = RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(1)
            s.rows.forEach { items.addItem(it.id.hashCode().toLong(), row(app, it)) }
            setRemoteAdapter(R.id.outcome_list, items.build())
            // 每一列的網址由 fillInIntent 帶進來，所以樣板要 MUTABLE；目標是寫死的 Activity
            setPendingIntentTemplate(
                R.id.outcome_list,
                PendingIntent.getActivity(app, 21, openIntent(app), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE),
            )
        }

    private fun row(app: Context, r: RadarWidgetModel.Row) = RemoteViews(app.packageName, R.layout.widget_radar_row).apply {
        setTextViewText(R.id.radar_title, r.title)
        setTextViewText(R.id.radar_text, r.text)
        setTextViewText(R.id.radar_tag, r.tag)
        val (bg, ink) = when (r.kind) {
            Kind.PODCAST_FAILED -> R.drawable.outcome_chip_wait to R.color.outcome_wait_ink
            Kind.PODCAST_DONE -> R.drawable.outcome_chip_done to R.color.outcome_done
            Kind.PODCAST, Kind.ITEM -> R.drawable.outcome_chip_quiet to R.color.outcome_quiet_ink
        }
        setInt(R.id.radar_tag, "setBackgroundResource", bg)
        setTextColor(R.id.radar_tag, app.getColor(ink))
        setOnClickFillInIntent(
            R.id.radar_row,
            Intent().putExtra(RadarOpenActivity.EXTRA_URL, r.url).putExtra(RadarOpenActivity.EXTRA_LISTEN, r.kind == Kind.PODCAST_DONE),
        )
    }

    private fun openIntent(app: Context) = Intent(app, RadarOpenActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    private fun openSite(app: Context) = PendingIntent.getActivity(app, 23, openIntent(app), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
}

class RadarWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) = refresh(context, "定時")

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == RadarWidgets.ACTION_REFRESH) refresh(context, "手動")
    }

    private fun refresh(context: Context, why: String) {
        val pending = goAsync()
        RadarWidgets.refresh(context, why) { pending.finish() }
    }

    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle?) =
        RadarWidgets.redraw(context)

    override fun onEnabled(context: Context) = HLog.i("新知小工具", "放上桌面")
    override fun onDisabled(context: Context) = HLog.i("新知小工具", "桌面上已經沒有了")
}

/** 小工具的跳板：沒有畫面。做好的 Podcast 開 SoundFlow，其他開網頁（原因見 [OutcomeOpenActivity]） */
class RadarOpenActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val player = if (intent.getBooleanExtra(EXTRA_LISTEN, false)) {
            SOUNDFLOW.firstNotNullOfOrNull { packageManager.getLaunchIntentForPackage(it) }
        } else null
        val target = player ?: Intent(Intent.ACTION_VIEW, Uri.parse(RadarWidgetModel.safeUrl(intent.getStringExtra(EXTRA_URL))))
            .putExtra(Browser.EXTRA_APPLICATION_ID, packageName) // 瀏覽器會重複用同一個分頁
        HLog.i("新知小工具", if (player != null) "打開 SoundFlow" else "打開網頁")
        runCatching { startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure {
            HLog.w("新知小工具", "打不開 ${it.javaClass.simpleName}")
            Toast.makeText(this, "手機上沒有可以開網頁的 APP", Toast.LENGTH_LONG).show()
        }
        finish()
    }

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_LISTEN = "listen"
        private val SOUNDFLOW = listOf("tw.hoonsor.soundflow", "tw.hoonsor.soundflow.lab")
    }
}
