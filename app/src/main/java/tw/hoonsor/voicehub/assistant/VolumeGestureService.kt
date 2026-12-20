package tw.hoonsor.voicehub.assistant

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings as SysSettings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import tw.hoonsor.voicehub.Graph
import tw.hoonsor.voicehub.R
import tw.hoonsor.voicehub.voice.VolumeBinding
import tw.hoonsor.voicehub.voice.VolumeBindings
import tw.hoonsor.voicehub.voice.VolumeGestureDispatcher
import tw.hoonsor.voicehub.voice.VolumePattern
import tw.hoonsor.voicehub.voice.VolumePatterns
import tw.hoonsor.voicehub.voice.VolumeRestorePlan
import tw.hoonsor.voicehub.voice.VolumeSpeed
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 音量鍵手勢的偵測與叫出，前台服務和無障礙服務共用。
 * 來源有兩種：系統的「媒體音量改變」廣播（藍牙耳機的絕對音量只有這個），
 * 以及無障礙服務收到的實體音量鍵（時間是按下當下，不會因為 ColorOS 延遲送達而失準）。
 * 同時偵測「叫出語音總控」與每一組開著的快捷動作（VolumeGestureDispatcher），任一組成功就清空全部。
 */
class VolumeGestureCore(private val ctx: Context, private val source: String) {
    private val audio = ctx.getSystemService(AudioManager::class.java)
    /** key＝null 是「叫出語音總控」，其他是快捷動作 */
    private var detector = newDetector()
    /** 自己還原音量時會再收到廣播，這段時間內忽略 */
    private var ignoreUntil = 0L
    /** 同一次按鍵會同時收到按鍵事件和音量廣播，有按鍵事件時忽略緊接著的廣播 */
    private var lastKeyAt = 0L
    /** 手勢成功後還原音量的時機（ColorOS 可能放開按鍵才改音量，要等放開再還原） */
    private val restorePlan = VolumeRestorePlan()
    private val main = Handler(Looper.getMainLooper())
    var enabled = true

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!enabled) return
            val stream = intent.getIntExtra(EXTRA_STREAM, -1)
            if (stream != AudioManager.STREAM_MUSIC) return
            val after = intent.getIntExtra(EXTRA_VALUE, -1)
            val before = intent.getIntExtra(EXTRA_PREV, -1)
            if (after < 0 || before < 0 || after == before) return
            val now = SystemClock.elapsedRealtime()
            if (now < ignoreUntil || now < VolumeGestureService.selfAdjustUntil || now - lastKeyAt < 700) {
                detector.sync(after)
                return
            }
            handle(before, after, now, "音量 $before → $after", observed = true)
        }
    }

    fun register() {
        // 系統送的廣播，不需要對其他 APP 開放
        val filter = IntentFilter(ACTION_VOLUME_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED) else ctx.registerReceiver(receiver, filter)
        detector.sync(audio.getStreamVolume(AudioManager.STREAM_MUSIC))
    }

    fun unregister() {
        main.removeCallbacks(settleTask)
        main.removeCallbacks(applyRestore)
        main.removeCallbacks(verifyRestore)
        runCatching { ctx.unregisterReceiver(receiver) }
    }

    fun reload() {
        main.removeCallbacks(settleTask)
        detector = newDetector().also { it.sync(audio.getStreamVolume(AudioManager.STREAM_MUSIC)) }
    }

    private fun newDetector(): VolumeGestureDispatcher<VolumeBinding?> {
        val s = Graph.settings
        val entries = mutableListOf<Pair<VolumeBinding?, List<Int>>>()
        // 叫出語音總控排第一：設定重複時（例如還原舊備份）以它為準
        if (s.volumeGesture) entries += null to VolumePattern.of(s.volumePattern).steps
        VolumeBindings.parse(s.volumeBindings).filter { it.enabled }.forEach { b ->
            VolumePatterns.stepsOf(b.pattern)?.let { entries += b to it }
        }
        return VolumeGestureDispatcher.ofSteps(entries, VolumeSpeed.of(s.volumeSpeed))
    }

    /** 等待時間到：等著的那一組沒有被接下來的按鍵推翻，執行它 */
    private val settleTask = Runnable {
        val m = detector.timeout(SystemClock.elapsedRealtime()) ?: return@Runnable
        act(m, "（${detector.settleMs / 1000.0} 秒內沒再按）")
    }

    /** 無障礙服務收到實體音量鍵（按下那一刻，音量還沒變）；dir：+1 加、-1 減，eventTime 是 KeyEvent 的 uptimeMillis */
    fun onKey(dir: Int, eventTime: Long) {
        if (!enabled) return
        val now = SystemClock.elapsedRealtime()
        // 已經還原過、又按了新的一下：是使用者要調音量，不再補設，以免跟他搶
        if (restorePlan.keyDown()) main.removeCallbacks(verifyRestore)
        if (now < ignoreUntil || now < VolumeGestureService.selfAdjustUntil) return
        lastKeyAt = now
        // 換算成 elapsedRealtime，跟廣播用同一把尺
        val at = now - (SystemClock.uptimeMillis() - eventTime)
        val before = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        handle(before, before + dir, at, "按鍵${if (dir > 0) "加" else "減"}（音量 $before）")
    }

    /** 無障礙服務收到音量鍵放開：有等著的還原，等系統套用完這一下再還原 */
    fun onKeyUp() {
        val delay = restorePlan.keyUp() ?: return
        main.removeCallbacks(applyRestore)
        main.postDelayed(applyRestore, delay)
    }

    private fun handle(before: Int, after: Int, at: Long, what: String, observed: Boolean = false) {
        val match = if (observed) detector.feedObserved(before, after, at) else detector.feed(before, after, at)
        main.removeCallbacks(settleTask)
        if (match == null) {
            val waiting = detector.pendingMatch
            val deadline = detector.pendingDeadline
            if (waiting != null && deadline != null) {
                // 可能是更長按法的開頭：等一下沒再按才執行
                main.postDelayed(settleTask, (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                VolumeGestureService.log("[$source] $what：符合「${waiting.short}」，等 ${detector.settleMs / 1000.0} 秒看有沒有再按")
            } else {
                VolumeGestureService.log("[$source] $what")
            }
            return
        }
        act(match, what)
    }

    private fun act(match: VolumeGestureDispatcher.Match<VolumeBinding?>, what: String) {
        val binding = match.key
        if (binding != null) {
            // 快捷動作：鎖定時照樣執行（不受「螢幕鎖定時叫出」限制），目標 APP 的畫面自己會處理鎖定畫面
            val locked = runCatching { LockLaunch.locked(ctx) }.getOrDefault(false)
            restore(match.original)
            Graph.appScope.launch {
                runCatching { VolumeShortcutRunner.run(ctx, binding, "[$source] 按法${match.short}", locked) }
                    .onFailure { VolumeGestureService.log("[$source] 按法${match.short}：執行 ${binding.displayName} → 失敗：${it.javaClass.simpleName}") }
            }
            return
        }
        if (!LockLaunch.allowed(ctx)) {
            VolumeGestureService.log("[$source] $what：按法正確，但螢幕鎖定中，不叫出（設定可改）")
            return
        }
        restore(match.original)
        VolumeGestureService.log("[$source] $what：按法正確，叫出語音總控（${launch()}）")
    }

    /** 把音量還原到這組按法第一下之前；時機見 [VolumeRestorePlan] */
    private fun restore(original: Int) {
        main.removeCallbacks(applyRestore)
        main.removeCallbacks(verifyRestore)
        val delay = restorePlan.start(original)
        ignoreUntil = SystemClock.elapsedRealtime() + restorePlan.ignoreMs
        main.postDelayed(applyRestore, delay)
    }

    private val applyRestore: Runnable = Runnable {
        main.removeCallbacks(applyRestore)
        val target = restorePlan.target ?: return@Runnable
        val now = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        restorePlan.apply(now)?.let { runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, it, 0) } }
        detector.sync(target)
        val n = restorePlan.tries
        VolumeGestureService.log("[$source] 還原音量：$now → $target${if (n > 1) "（第 $n 次）" else ""}")
        ignoreUntil = SystemClock.elapsedRealtime() + restorePlan.verifyMs + 300
        main.postDelayed(verifyRestore, restorePlan.verifyMs)
    }

    private val verifyRestore: Runnable = Runnable {
        val target = restorePlan.target ?: return@Runnable
        val now = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        when (restorePlan.verify(now)) {
            VolumeRestorePlan.Verify.RETRY -> applyRestore.run()
            VolumeRestorePlan.Verify.GAVE_UP -> {
                VolumeGestureService.log("[$source] 還原音量沒成功：現在 $now，應為 $target")
                detector.sync(now)
            }
            else -> detector.sync(now)
        }
    }

    private fun launch(): String = AssistantLauncher.launch(ctx, VolumeGestureService::log)

    private companion object {
        const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
        const val EXTRA_STREAM = "android.media.EXTRA_VOLUME_STREAM_TYPE"
        const val EXTRA_VALUE = "android.media.EXTRA_VOLUME_STREAM_VALUE"
        const val EXTRA_PREV = "android.media.EXTRA_PREV_VOLUME_STREAM_VALUE"
    }
}

/**
 * 音量鍵待命（前台服務）：在背景等音量變化，按出設定的按法就叫出對話畫面並把音量調回。
 * 不錄音、不連網、不輪詢；音量沒變時完全不佔 CPU。Android 規定要常駐通知，否則會被關掉。
 * ColorOS 會延遲送廣播給背景 APP，所以無障礙服務開著時改由它負責，這裡只保留通知。
 */
class VolumeGestureService : Service() {
    private lateinit var core: VolumeGestureCore
    private var screenOffKeys: ScreenOffVolumeKeys? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFY_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFY_ID, notification())
        }
        core = VolumeGestureCore(this, "通知")
        core.register()
        // 螢幕關著時系統不把音量鍵交給 APP：開媒體工作階段讓音量鍵改媒體音量，音量變化廣播照常由偵測接手
        screenOffKeys = ScreenOffVolumeKeys(this).also { it.start() }
        running.value = true
        tw.hoonsor.log.HLog.i("Service", "音量鍵待命服務啟動（前台）")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 每次啟動都重讀按法（設定頁換按法時會再 start 一次）
        core.reload()
        core.enabled = VolumeAccessibilityService.instance == null
        getSystemService(NotificationManager::class.java).notify(NOTIFY_ID, notification())
        // 之前開過的無障礙服務不見了（多半是更新 APP 後被系統關掉）：在桌面、藍牙耳機按會叫不出，提醒一次
        if (Graph.settings.volumeA11yWasOn && !VolumeAccessibilityService.isEnabledInSettings(this)) {
            Graph.settings.volumeA11yWasOn = false
            log("無障礙服務被關掉了（可能是更新 APP 後系統關閉的）")
            tapNotification(this, "音量鍵的無障礙服務被系統關掉了（常發生在更新 APP 後），在桌面或用藍牙耳機按會叫不出。點這裡打開語音總控，到 設定 › 音量鍵叫出 重新開啟。")
        }
        return START_STICKY
    }

    override fun onDestroy() {
        tw.hoonsor.log.HLog.i("Service", "音量鍵待命服務停止")
        core.unregister()
        screenOffKeys?.stop()
        screenOffKeys = null
        running.value = false
        super.onDestroy()
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.deleteNotificationChannel("volume_gesture") // v0.3.0 的最低優先度類別，ColorOS 會藏到看不到
        nm.createNotificationChannel(NotificationChannel(CHANNEL_IDLE, "音量鍵待命", NotificationManager.IMPORTANCE_LOW).apply {
            description = "音量鍵手勢需要的常駐通知，可以在系統設定把這個類別收起來"
            setShowBadge(false)
        })
        val s = Graph.settings
        val shortcuts = VolumeBindings.parse(s.volumeBindings).filter { it.enabled }
        val text = listOfNotNull(
            if (s.volumeGesture) "按「${VolumePattern.of(s.volumePattern).label}」叫出語音總控" else null,
            shortcuts.takeIf { it.isNotEmpty() }?.let { list -> list.joinToString("、") { "「${VolumePatterns.short(it.pattern)}」${it.actionTitle.ifBlank { it.action }}" } },
        ).joinToString("；")
        return Notification.Builder(this, CHANNEL_IDLE)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle("音量鍵待命中")
            .setContentText(text.ifBlank { "音量鍵待命中" })
            .setStyle(Notification.BigTextStyle().bigText(text.ifBlank { "音量鍵待命中" }))
            .setContentIntent(openAssistant(this))
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL_IDLE = "volume_gesture_idle"
        private const val CHANNEL_ALERT = "volume_gesture_alert"
        private const val NOTIFY_ID = 41
        private const val TAP_ID = 42
        private const val LOG_MAX = 20

        private val running = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = running.asStateFlow()

        private val logFlow = MutableStateFlow<List<String>>(emptyList())
        /** 最近的偵測紀錄（新的在前），設定頁顯示，用來確認耳機按鍵有沒有被收到 */
        val events: StateFlow<List<String>> = logFlow.asStateFlow()

        fun log(msg: String) {
            val time = SimpleDateFormat("HH:mm:ss.S", Locale.TAIWAN).format(Date())
            val msg = msg + ScreenOffVolumeKeys.stateTag()
            logFlow.value = (listOf("$time  $msg") + logFlow.value).take(LOG_MAX)
            // 同一筆也寫進 APP Log（會留存、可匯出）；畫面上只顯示最近 LOG_MAX 筆
            tw.hoonsor.log.HLog.i("偵測", msg)
        }

        fun clearLog() { logFlow.value = emptyList() }

        /**
         * 語音總控自己調音量（例如「音量調到 30」一格一格調）時，這段時間的音量變化不當成音量鍵手勢，
         * 否則連續調高會被誤判成「叫出語音總控」的按法。用 elapsedRealtime。
         */
        @Volatile var selfAdjustUntil = 0L
        fun ignoreSelfAdjust(ms: Long) { selfAdjustUntil = SystemClock.elapsedRealtime() + ms }

        private fun openAssistant(ctx: Context) = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, AssistantActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        /** 沒辦法直接跳出畫面時，發一則可以點的通知 */
        fun tapNotification(ctx: Context, reason: String) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ALERT, "音量鍵叫出提醒", NotificationManager.IMPORTANCE_HIGH))
            nm.notify(
                TAP_ID,
                Notification.Builder(ctx, CHANNEL_ALERT)
                    .setSmallIcon(R.drawable.ic_tile)
                    .setContentTitle("點這裡開始對話")
                    .setContentText(reason)
                    .setStyle(Notification.BigTextStyle().bigText(reason))
                    .setContentIntent(openAssistant(ctx))
                    .setAutoCancel(true)
                    .setTimeoutAfter(15_000)
                    .build(),
            )
        }

        /** 依設定開或關。從背景（開機、更新後）啟動被系統拒絕時不當掉，等下次打開 APP 再啟動 */
        fun sync(context: Context) {
            val intent = Intent(context, VolumeGestureService::class.java)
            if (Graph.settings.volumeListening) {
                runCatching { context.startForegroundService(intent) }
                    .onFailure { log("無法啟動待命服務：${it.javaClass.simpleName}（打開語音總控一次即可）") }
            } else {
                context.stopService(intent)
            }
            VolumeAccessibilityService.instance?.reload()
        }
    }
}

/** 開機與 APP 更新後恢復音量鍵待命 */
class VolumeGestureBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            VolumeGestureService.sync(context)
        }
    }
}
