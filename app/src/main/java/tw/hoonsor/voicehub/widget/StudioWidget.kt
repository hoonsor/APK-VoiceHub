package tw.hoonsor.voicehub.widget

import android.annotation.TargetApi
import android.app.Activity
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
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
import tw.hoonsor.voicehub.studio.Studio
import tw.hoonsor.voicehub.studio.StudioAskActivity
import tw.hoonsor.voicehub.studio.StudioModel
import tw.hoonsor.voicehub.studio.StudioModel.State
import tw.hoonsor.voicehub.studio.Studios
import java.time.ZoneId

/**
 * 工坊小工具（F53）：最近的作品與製作進度，點一件開那一頁；「說需求」打開語音小卡 [StudioAskActivity]。
 * 每個工坊共用這一份，差別只在 [Studio] 的設定。做好的通知由 [StudioWatchJob] 盯著，沒放小工具也會通知。
 */
object StudioWidgets {
    const val ACTION_REFRESH = "tw.hoonsor.voicehub.widget.STUDIO_REFRESH"
    const val ACTION_CHECK = "tw.hoonsor.voicehub.widget.STUDIO_CHECK"
    const val EXTRA_KEY = "studio"
    internal const val TAG = "工坊小工具"
    private const val CHANNEL = "studio_done"
    private const val JOB_BASE = 0x4B4B0100
    private const val TIMEOUT_MS = 6_000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun prefs(ctx: Context, s: Studio) = ctx.getSharedPreferences("studio_${s.key}", Context.MODE_PRIVATE)
    private fun load(ctx: Context, s: Studio) = StudioModel.decode(prefs(ctx, s).getString("snapshot", null))
    private fun watches(ctx: Context, s: Studio) = StudioModel.decodeWatches(prefs(ctx, s).getString("watches", null))
    private fun component(ctx: Context, s: Studio) = ComponentName(ctx, s.provider)
    private fun ids(ctx: Context, s: Studio): IntArray = AppWidgetManager.getInstance(ctx).getAppWidgetIds(component(ctx, s))
    private fun code(s: Studio, n: Int) = 100 + Studios.ALL.indexOf(s) * 10 + n

    fun watching(ctx: Context, s: Studio) = watches(ctx, s).isNotEmpty()

    fun client(s: Studio) = SessionBridgeClient({ Graph.settings.studioUrl(s) }, onLog = { HLog.i(TAG, "${s.key} $it") })

    /** 讓桌面跳出「加到桌面」的確認；桌面不支援回 false */
    fun requestPin(ctx: Context, s: Studio): Boolean {
        val mgr = AppWidgetManager.getInstance(ctx)
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && mgr.isRequestPinAppWidgetSupported &&
            runCatching { mgr.requestPinAppWidget(component(ctx, s), null, null) }.getOrDefault(false)
    }

    /** 連線更新、重畫、做好的發通知。桌面上沒有、也沒有要盯的就不連線 */
    fun refresh(ctx: Context, s: Studio, why: String, onDone: () -> Unit = {}) {
        val app = ctx.applicationContext
        if (ids(app, s).isEmpty() && watches(app, s).isEmpty()) return onDone()
        redraw(app, s, refreshing = true)
        scope.launch {
            try {
                val raw = client(s).getRaw("/api/projects", "PROJECTS", TIMEOUT_MS)
                val news = synchronized(this@StudioWidgets) {
                    val u = StudioModel.onProjects(s, load(app, s), watches(app, s), raw, System.currentTimeMillis(), ZoneId.systemDefault())
                    prefs(app, s).edit().putString("snapshot", StudioModel.encode(u.snapshot)).putString("watches", StudioModel.encodeWatches(u.watches)).commit()
                    HLog.i(TAG, "${s.key} 更新（$why）：${u.snapshot.failure ?: "成功"}，${u.snapshot.rows.size} 列，盯 ${u.watches.size}，通知 ${u.news.size}")
                    u.news
                }
                news.forEach { notify(app, s, it) }
                schedule(app, s, replace = false)
            } catch (e: Exception) {
                HLog.w(TAG, "${s.key} 更新出錯 ${e.javaClass.simpleName}")
            } finally {
                redraw(app, s)
                onDone()
            }
        }
    }

    /** 剛送出一份草稿：開始盯，做好發通知 */
    fun watch(ctx: Context, s: Studio, id: String) {
        val app = ctx.applicationContext
        synchronized(this) {
            val now = StudioModel.Watch(id, System.currentTimeMillis())
            prefs(app, s).edit().putString("watches", StudioModel.encodeWatches(watches(app, s).filter { it.id != id } + now)).commit()
        }
        schedule(app, s, replace = true)
    }

    /**
     * 還有要盯的就排下一次。主要靠精準鬧鐘：JobScheduler 的「時間到」用的是不精準鬧鐘，排 1 分鐘實測會晚到 5～9 分鐘，
     * 手機休眠時也不會叫醒。排程留作備援（鬧鐘可能被 ColorOS 清掉），[replace] 為 false 時已經排了就不動。
     */
    fun schedule(ctx: Context, s: Studio, replace: Boolean) {
        val app = ctx.applicationContext
        val js = app.getSystemService(JobScheduler::class.java) ?: return
        val job = JOB_BASE + Studios.ALL.indexOf(s)
        val wait = StudioModel.nextCheckMs(watches(app, s), System.currentTimeMillis()) ?: return
        val at = SystemClock.elapsedRealtime() + wait
        val check = PendingIntent.getBroadcast(app, code(s, 6), Intent(app, s.provider).setAction(ACTION_CHECK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        runCatching {
            val am = app.getSystemService(AlarmManager::class.java)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, check)
            else am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, check)
        }.onFailure { HLog.w(TAG, "設不了鬧鐘 ${it.javaClass.simpleName}") }
        if (!replace && js.getPendingJob(job) != null) return
        runCatching {
            js.schedule(
                JobInfo.Builder(job, ComponentName(app, StudioWatchJob::class.java))
                    .setMinimumLatency(wait + 60_000L)
                    .setPersisted(true)
                    .build(),
            )
        }.onFailure { HLog.w(TAG, "排不了下一次檢查 ${it.javaClass.simpleName}") }
    }

    /** APP 啟動時：排程可能被 ColorOS 清掉，補排 */
    fun resume(ctx: Context) = Studios.ALL.forEach { schedule(ctx, it, replace = false) }

    internal fun studioOfJob(id: Int): Studio? = Studios.ALL.getOrNull(id - JOB_BASE)

    private fun notify(app: Context, s: Studio, n: StudioModel.News) {
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "工坊做好了", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "草稿畫好、作品做好或沒做成時通知" },
        )
        // 每一件的內容不同：用 data 區分，不同通知才不會共用同一個 PendingIntent
        val open = openIntent(app, s).putExtra(StudioOpenActivity.EXTRA_PATH, n.path).setData(Uri.parse("studio:${s.key}/${n.id}"))
        runCatching {
            nm.notify(
                n.id, code(s, 9),
                Notification.Builder(app, CHANNEL)
                    .setSmallIcon(s.icon)
                    .setContentTitle(n.title)
                    .setContentText(n.text)
                    .setSubText(s.name)
                    .setStyle(Notification.BigTextStyle().bigText(n.text))
                    .setContentIntent(PendingIntent.getActivity(app, code(s, 5), open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                    .setAutoCancel(true)
                    .build(),
            )
        }.onFailure { HLog.w(TAG, "發不了通知 ${it.javaClass.simpleName}") }
    }

    // ---- 畫面 ----

    fun redraw(ctx: Context, s: Studio, refreshing: Boolean = false) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val app = ctx.applicationContext
        val mgr = AppWidgetManager.getInstance(app)
        val snap = load(app, s)
        val h = StudioModel.header(snap, System.currentTimeMillis(), ZoneId.systemDefault(), refreshing)
        for (id in ids(app, s)) {
            val w = OutcomeWidgets.widthDp(app, mgr, id)
            mgr.updateAppWidget(id, if (w in 1 until 200) compact(app, s, snap, h) else full(app, s, snap, h, w))
        }
    }

    private fun frame(app: Context, s: Studio, layout: Int, h: StudioModel.Header) = RemoteViews(app.packageName, layout).apply {
        setImageViewResource(R.id.studio_icon, s.icon)
        setTextViewText(R.id.studio_name, s.name)
        setTextViewText(R.id.studio_status, h.status)
        setTextColor(R.id.studio_status, app.getColor(if (h.warn) R.color.outcome_done else R.color.outcome_soft))
        setOnClickPendingIntent(R.id.studio_header, openHome(app, s))
        setOnClickPendingIntent(
            R.id.studio_ask,
            PendingIntent.getActivity(app, code(s, 2), StudioAskActivity.intent(app, s), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
        )
        setOnClickPendingIntent(
            R.id.studio_refresh,
            PendingIntent.getBroadcast(app, code(s, 3), Intent(app, s.provider).setAction(ACTION_REFRESH), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
        )
    }

    private fun compact(app: Context, s: Studio, snap: StudioModel.Snapshot, h: StudioModel.Header) = frame(app, s, R.layout.widget_studio_small, h).apply {
        setTextViewText(R.id.studio_sub, h.sub.ifEmpty { snap.failure ?: "正在讀取…" })
    }

    @TargetApi(Build.VERSION_CODES.S)
    private fun full(app: Context, s: Studio, snap: StudioModel.Snapshot, h: StudioModel.Header, width: Int) = frame(app, s, R.layout.widget_studio, h).apply {
        // 窄的時候斷線說明比件數重要
        setTextViewText(R.id.studio_sub, if (h.warn && width in 1 until 340) "" else h.sub)
        setOnClickPendingIntent(R.id.studio_open, openHome(app, s))
        val empty = StudioModel.emptyText(s, snap)
        setViewVisibility(R.id.studio_list, if (empty == null) View.VISIBLE else View.GONE)
        setViewVisibility(R.id.studio_empty, if (empty == null) View.GONE else View.VISIBLE)
        setTextViewText(R.id.studio_empty, empty ?: "")
        val items = RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(1)
        snap.rows.forEach { items.addItem(it.id.hashCode().toLong(), row(app, it)) }
        setRemoteAdapter(R.id.studio_list, items.build())
        // 每一列的頁面由 fillInIntent 帶進來，所以樣板要 MUTABLE；目標是寫死的 Activity，而且只開工坊自己的網址
        setPendingIntentTemplate(
            R.id.studio_list,
            PendingIntent.getActivity(app, code(s, 1), openIntent(app, s), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE),
        )
    }

    private fun row(app: Context, r: StudioModel.Row) = RemoteViews(app.packageName, R.layout.widget_radar_row).apply {
        setTextViewText(R.id.radar_title, r.title)
        setTextViewText(R.id.radar_text, r.text)
        setTextViewText(R.id.radar_tag, r.tag)
        val (bg, ink) = when (r.state) {
            State.FAILED -> R.drawable.outcome_chip_wait to R.color.outcome_wait_ink
            State.BUSY -> R.drawable.outcome_chip_done to R.color.outcome_done
            State.DRAFT, State.DONE -> R.drawable.outcome_chip_quiet to R.color.outcome_quiet_ink
        }
        setInt(R.id.radar_tag, "setBackgroundResource", bg)
        setTextColor(R.id.radar_tag, app.getColor(ink))
        setOnClickFillInIntent(R.id.radar_row, Intent().putExtra(StudioOpenActivity.EXTRA_PATH, r.path))
    }

    private fun openIntent(app: Context, s: Studio) =
        Intent(app, StudioOpenActivity::class.java).putExtra(EXTRA_KEY, s.key).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun openHome(app: Context, s: Studio) =
        PendingIntent.getActivity(app, code(s, 4), openIntent(app, s), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
}

/** 每個工坊一個子類別（桌面的小工具清單是一個接收器一格） */
abstract class StudioWidgetProvider(private val studio: () -> Studio) : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) = refresh(context, "定時")

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == StudioWidgets.ACTION_REFRESH) refresh(context, "手動")
        if (intent.action == StudioWidgets.ACTION_CHECK && StudioWidgets.watching(context, studio())) refresh(context, "等做好")
    }

    private fun refresh(context: Context, why: String) {
        val pending = goAsync()
        StudioWidgets.refresh(context, studio(), why) { pending.finish() }
    }

    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle?) =
        StudioWidgets.redraw(context, studio())

    override fun onEnabled(context: Context) = HLog.i(StudioWidgets.TAG, "${studio().key} 放上桌面")
    override fun onDisabled(context: Context) = HLog.i(StudioWidgets.TAG, "${studio().key} 桌面上已經沒有了")
}

class ImageStudioWidgetProvider : StudioWidgetProvider({ Studios.IMAGE })
class DeckStudioWidgetProvider : StudioWidgetProvider({ Studios.DECK })
class MotionStudioWidgetProvider : StudioWidgetProvider({ Studios.MOTION })

/** 有東西在做時，隔一段時間看一次，做好就通知 */
class StudioWatchJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val s = StudioWidgets.studioOfJob(params.jobId) ?: return false
        StudioWidgets.refresh(this, s, "等做好") {
            jobFinished(params, false)
            StudioWidgets.schedule(this, s, replace = true) // 要在結束之後排：同編號的工作還在跑時重排會把自己停掉
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = true
}

/** 小工具與通知的跳板：沒有畫面，用瀏覽器開工坊的某一頁（原因見 [OutcomeOpenActivity]） */
class StudioOpenActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val s = Studios.of(intent.getStringExtra(StudioWidgets.EXTRA_KEY)) ?: return finish()
        val base = Graph.settings.studioUrl(s)
        if (StudioModel.needsTailscale(base, vpnOn(this))) {
            Toast.makeText(this, "手機的 Tailscale 好像沒開，${s.name}可能打不開", Toast.LENGTH_LONG).show()
        }
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(StudioModel.pageUrl(base, intent.getStringExtra(EXTRA_PATH))))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(Browser.EXTRA_APPLICATION_ID, packageName) // 瀏覽器會重複用同一個分頁
        HLog.i(StudioWidgets.TAG, "${s.key} 打開網頁")
        runCatching { startActivity(view) }.onFailure {
            HLog.w(StudioWidgets.TAG, "打不開 ${it.javaClass.simpleName}")
            Toast.makeText(this, "手機上沒有可以開網頁的 APP", Toast.LENGTH_LONG).show()
        }
        finish()
    }

    companion object {
        const val EXTRA_PATH = "path"

        fun vpnOn(ctx: Context): Boolean = runCatching {
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }.getOrDefault(true) // 查不到就不要亂提醒
    }
}
