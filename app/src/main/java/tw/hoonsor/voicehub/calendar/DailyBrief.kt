package tw.hoonsor.voicehub.calendar

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.ApplicationExitInfo
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import tw.hoonsor.voicehub.Graph
import tw.hoonsor.voicehub.R
import tw.hoonsor.voicehub.ui.MainActivity
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.json.JSONObject
import tw.hoonsor.voicehub.agent.ToolRegistry
import tw.hoonsor.voicehub.assistant.VolumeGestureService

/**
 * 每天定時唸行程（從今天或明天起，連續 1～3 天）：AlarmManager 精準鬧鐘 → [DailyBriefReceiver] → [DailyBriefService]（前台服務，唸完就結束）。
 * 開機、更新 APP、改時間或時區後重新排程（[DailyBriefReceiver] 一起處理）。
 */
object DailyBrief {
    private const val TAG = "DailyBrief"
    const val ACTION_FIRE = "tw.hoonsor.voicehub.BRIEF_FIRE"
    const val MAX_DAYS = 3

    /** 定時播報觸發後重排時，把「現在」往後推這麼多分鐘：鬧鐘提早幾秒觸發也不會又排到今天同一個時間 */
    const val REFIRE_GUARD_MIN = 10L

    /** 這一次定時播報的鍵：日期＋設定的時間（純邏輯，有測試）。改了播報時間就是新的鍵，當天會照新時間再唸 */
    fun fireKey(now: LocalDateTime, minuteOfDay: Int): String = "${now.toLocalDate()}@$minuteOfDay"

    /** 定時觸發要不要唸：同一個鍵唸過就不唸（純邏輯，有測試） */
    fun shouldFire(lastKey: String?, now: LocalDateTime, minuteOfDay: Int): Boolean = lastKey != fireKey(now, minuteOfDay)

    fun isWeekend(d: LocalDate) = d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY

    /** 這一天的播報時間：星期六、日有另外設（[weekendMinute] ≥ 0）就用週末的（純邏輯，有測試） */
    fun minuteOn(date: LocalDate, weekdayMinute: Int, weekendMinute: Int): Int =
        if (weekendMinute >= 0 && isWeekend(date)) weekendMinute else weekdayMinute

    /** 設定裡這一天的播報時間 */
    fun minuteOn(date: LocalDate): Int = Graph.settings.let { minuteOn(date, it.briefMinute, it.briefWeekendMinute) }

    /** 下一次要唸的時間，平日、週末時間可以不同（純邏輯，有測試） */
    fun nextFire(now: LocalDateTime, weekdayMinute: Int, weekendMinute: Int): LocalDateTime {
        val d = now.toLocalDate()
        val today = d.atStartOfDay().plusMinutes(minuteOn(d, weekdayMinute, weekendMinute).toLong())
        if (today.isAfter(now)) return today
        val t = d.plusDays(1)
        return t.atStartOfDay().plusMinutes(minuteOn(t, weekdayMinute, weekendMinute).toLong())
    }

    /** 下一次要唸的時間（純邏輯，有測試） */
    fun nextFire(now: LocalDateTime, minuteOfDay: Int): LocalDateTime {
        val today = now.toLocalDate().atStartOfDay().plusMinutes(minuteOfDay.toLong())
        return if (today.isAfter(now)) today else today.plusDays(1)
    }

    /** 這次要唸的日子：start 0＝今天、1＝明天，連續 days 天；不唸週末時拿掉星期六、日（純邏輯，有測試） */
    fun dates(today: LocalDate, start: Int, days: Int, weekend: Boolean): List<LocalDate> =
        (0 until days.coerceIn(1, MAX_DAYS)).map { today.plusDays(start.coerceIn(0, 1).toLong() + it) }
            .filter { weekend || (it.dayOfWeek != DayOfWeek.SATURDAY && it.dayOfWeek != DayOfWeek.SUNDAY) }

    /** 倬的天氣（tw.hoonsor.weather）的 Agent API；LAB 版由 ToolRegistry 依動作名找到 */
    const val WEATHER_PKG = "tw.hoonsor.weather"

    /**
     * 要跟天氣 APP 要哪些播報（純邏輯，有測試）：唸到今天 → weather_today（現在到晚上，place=auto：今天上班查學校、其他查家）；
     * 唸到明天 → weather_tomorrow（place=auto：明天上班查學校、其他查家）。後天以後天氣 APP 沒有單日播報，不唸。
     */
    fun weatherCalls(today: LocalDate, dates: List<LocalDate>): List<Pair<String, JSONObject>> = buildList {
        if (today in dates) add("weather_today" to JSONObject().put("place", "auto"))
        if (today.plusDays(1) in dates) add("weather_tomorrow" to JSONObject().put("place", "auto"))
    }

    /**
     * 別的 APP 正在響鬧鐘或來電鈴聲（純邏輯，有測試）：傳入目前所有播放中的 usage（AudioManager.activePlaybackConfigurations）。
     * 每日播報還沒開始唸時呼叫，所以看到的鬧鐘聲一定是別人的（倬 2026-12-04：7 點鬧鐘同時響，播報被蓋掉）。
     */
    fun otherAlarmPlaying(usages: List<Int>): Boolean =
        usages.any { it == AudioAttributes.USAGE_ALARM || it == AudioAttributes.USAGE_NOTIFICATION_RINGTONE }

    /** 等別的鬧鐘響完最多等多久；鬧鐘停了再等一下，讓人關完鬧鐘、拿起手機 */
    const val WAIT_ALARM_MAX_MS = 10 * 60_000L
    const val AFTER_ALARM_MS = 3_000L

    /** 唸到一半被別的聲音搶走（貪睡鬧鐘再響、來電）最多重唸幾次 */
    const val MAX_REPLAY = 2

    /** 寫進 設定 › 偵測紀錄（可匯出），同時寫 Logcat */
    fun log(msg: String) {
        VolumeGestureService.log("[每日行程] $msg")
        Log.i(TAG, msg)
    }

    /** 天氣 APP v0.8.0 以前沒有 weather_today：退回 weather_now（目前位置，現在到接下來幾小時） */
    fun weatherFallback(action: String): Pair<String, JSONObject>? = when (action) {
        "weather_today" -> "weather_now" to JSONObject().put("place", "current")
        else -> null
    }

    /** 手機上有沒有倬的天氣（正式版或 LAB 版） */
    fun weatherInstalled(ctx: Context): Boolean = listOf(WEATHER_PKG, "$WEATHER_PKG.lab").any { pkg ->
        runCatching { ctx.packageManager.getPackageInfo(pkg, 0) }.isSuccess
    }

    /** 設定頁與通知用：「明天」「今天、明天、後天」 */
    fun rangeWord(start: Int, days: Int): String =
        (0 until days.coerceIn(1, MAX_DAYS)).joinToString("、") { CalendarBrief.offsetWord(start.coerceIn(0, 1) + it) }

    private fun pending(ctx: Context) = PendingIntent.getBroadcast(
        ctx, 7, Intent(ctx, DailyBriefReceiver::class.java).setAction(ACTION_FIRE),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun canExact(ctx: Context) = ctx.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    /** 依設定排下一次或取消；回傳排好的時間（關閉時 null） */
    fun sync(ctx: Context, justFired: Boolean = false): LocalDateTime? {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = pending(ctx)
        am.cancel(pi)
        val s = Graph.settings
        if (!s.briefEnabled) return null
        val now = LocalDateTime.now()
        val at = nextFire(if (justFired) now.plusMinutes(REFIRE_GUARD_MIN) else now, s.briefMinute, s.briefWeekendMinute)
        val ms = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        runCatching {
            if (am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi) // 沒有精準鬧鐘權限：可能晚幾分鐘
        }.onFailure { log("排程失敗：${it.message}") }
        if (!am.canScheduleExactAlarms()) log("沒有精準鬧鐘權限，${at} 可能晚幾分鐘")
        return at
    }

    /** 立即試唸（設定頁的按鈕） */
    fun runNow(ctx: Context) {
        ctx.startForegroundService(Intent(ctx, DailyBriefService::class.java).putExtra(DailyBriefService.EXTRA_FORCE, true))
    }

    // ── 正在唸：給 APP 畫面顯示「停止」 ──

    /** 朗讀服務在跑（等別的鬧鐘、讀行程、唸）時為 true */
    val playing = kotlinx.coroutines.flow.MutableStateFlow(false)

    /** 停止正在唸的行程（APP 畫面的「停止」） */
    fun stop(ctx: Context) {
        runCatching { ctx.startService(Intent(ctx, DailyBriefService::class.java).setAction(DailyBriefService.ACTION_STOP)) }
            .onFailure { log("停止失敗：${it.message}") }
    }

    // ── 沒唸到的補救（倬 2026-12-07：清晨 05:30 被 ColorOS 電池管理強制停止，排好的鬧鐘跟著被清掉，早上沒唸） ──

    /** 排定時間過了多久以內打開 APP，會發「沒唸到」通知讓人補唸 */
    const val MISSED_WINDOW_MIN = 180L

    /** 排定時間過後至少等這麼久才算沒唸到：鬧鐘把 APP 叫起來時，App.onCreate 會比觸發的 Receiver 先跑 */
    const val MISSED_GRACE_MIN = 5L

    /** 今天排定的播報是不是錯過了（純邏輯，有測試） */
    fun missedToday(now: LocalDateTime, minuteOfDay: Int, lastKey: String?, weekend: Boolean, start: Int, days: Int): Boolean {
        val at = now.toLocalDate().atStartOfDay().plusMinutes(minuteOfDay.toLong())
        if (now.isBefore(at.plusMinutes(MISSED_GRACE_MIN))) return false
        if (now.isAfter(at.plusMinutes(MISSED_WINDOW_MIN))) return false
        if (dates(now.toLocalDate(), start, days, weekend).isEmpty()) return false
        return lastKey != fireKey(now, minuteOfDay)
    }

    /** 是誰把 APP 強制關掉（ApplicationExitInfo 的說明文字；純邏輯，有測試）；看不出來回 null */
    fun killerOf(description: String?): String? = when {
        description.isNullOrBlank() -> null
        "com.oplus.battery" in description || "com.coloros" in description || "com.oppo" in description -> "手機的電池管理（ColorOS）"
        "com.android.settings" in description -> "系統設定的「強制停止」"
        else -> null
    }

    /** 一筆結束紀錄（純資料，方便測試） */
    data class Exit(val timeMs: Long, val reason: Int, val description: String?)

    /** 最近 [days] 天被電池管理強制關閉的紀錄（新 → 舊；純邏輯，有測試） */
    fun batteryKills(exits: List<Exit>, nowMs: Long, days: Int = 7): List<Exit> = exits.filter {
        it.reason == ApplicationExitInfo.REASON_USER_REQUESTED && nowMs - it.timeMs <= days * 86_400_000L &&
            killerOf(it.description)?.startsWith("手機的電池管理") == true
    }.sortedByDescending { it.timeMs }

    /** 系統記錄的最近幾次結束原因 */
    fun exits(ctx: Context, max: Int = 20): List<Exit> = runCatching {
        ctx.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(ctx.packageName, 0, max)
            .map { Exit(it.timestamp, it.reason, it.description) }
    }.getOrDefault(emptyList())

    fun hhmm(ms: Long): String = java.time.Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
        .format(java.time.format.DateTimeFormatter.ofPattern("M/d HH:mm"))

    /** APP 啟動時呼叫：今天的播報時間過了卻沒唸（APP 被強制關閉、鬧鐘被清掉），發通知讓人按「現在唸」 */
    fun checkMissed(ctx: Context) {
        val s = Graph.settings
        if (!s.briefEnabled) return
        val now = LocalDateTime.now()
        val minute = minuteOn(now.toLocalDate())
        if (!missedToday(now, minute, s.briefLastKey, s.briefWeekend, s.briefStart, s.briefDays)) return
        val key = fireKey(now, minute)
        if (s.briefMissedKey == key) return
        s.briefMissedKey = key
        val last = exits(ctx, 1).firstOrNull()
        val who = last?.takeIf { it.reason == ApplicationExitInfo.REASON_USER_REQUESTED }?.let { e -> killerOf(e.description)?.let { "$it 在 ${hhmm(e.timeMs)} 把語音總控強制關閉，排好的播報跟著被清掉。" } }
        val time = "%02d:%02d".format(minute / 60, minute % 60)
        log("$time 的定時播報沒有觸發${who?.let { "（$it）" } ?: ""}，發通知讓你補唸")
        ensureChannels(ctx)
        val open = PendingIntent.getActivity(
            ctx, 4, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val play = PendingIntent.getForegroundService(
            ctx, 3, Intent(ctx, DailyBriefService::class.java).putExtra(DailyBriefService.EXTRA_FORCE, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = (who ?: "可能是語音總控被系統關掉，排好的播報被清掉了。") + "按「現在唸」補唸；常常發生的話，請看設定 › 每日行程提醒 的說明。"
        runCatching {
            ctx.getSystemService(NotificationManager::class.java).notify(
                DailyBriefService.MISSED_ID,
                Notification.Builder(ctx, DailyBriefService.CH_RESULT)
                    .setSmallIcon(R.drawable.ic_tile)
                    .setContentTitle("$time 的行程沒唸到")
                    .setContentText(text)
                    .setStyle(Notification.BigTextStyle().bigText(text))
                    .setContentIntent(open)
                    .addAction(Notification.Action.Builder(null, "現在唸", play).build())
                    .setAutoCancel(true)
                    .build(),
            )
        }
    }

    fun cancelMissed(ctx: Context) {
        runCatching { ctx.getSystemService(NotificationManager::class.java).cancel(DailyBriefService.MISSED_ID) }
    }

    /** 通知頻道（服務與「沒唸到」通知共用） */
    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        // 舊的「正在唸行程」是低重要度，ColorOS 會收進「靜音通知」，看不到「停止」（倬 2026-12-07）
        runCatching { nm.deleteNotificationChannel(DailyBriefService.CH_ONGOING_OLD) }
        nm.createNotificationChannel(
            NotificationChannel(DailyBriefService.CH_PLAYING, "正在唸行程（有停止鈕）", NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
        nm.createNotificationChannel(NotificationChannel(DailyBriefService.CH_RESULT, "每日行程", NotificationManager.IMPORTANCE_DEFAULT))
    }
}

class DailyBriefReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            DailyBrief.ACTION_FIRE -> {
                // 精準鬧鐘觸發時系統允許從背景啟動前台服務
                val s = Graph.settings
                val now = LocalDateTime.now()
                val minute = DailyBrief.minuteOn(now.toLocalDate())
                if (DailyBrief.shouldFire(s.briefLastKey, now, minute)) {
                    s.briefLastKey = DailyBrief.fireKey(now, minute)
                    DailyBrief.cancelMissed(context)
                    DailyBrief.log("定時觸發，開始準備")
                    runCatching { context.startForegroundService(Intent(context, DailyBriefService::class.java)) }
                        .onFailure { DailyBrief.log("無法啟動朗讀服務：${it.javaClass.simpleName} ${it.message}") }
                } else {
                    DailyBrief.log("又被觸發一次，今天這個時間已經唸過，略過")
                }
                val next = DailyBrief.sync(context, justFired = true)
                DailyBrief.log("下一次：$next")
            }
            else -> DailyBrief.sync(context) // 開機、更新 APP、改時間、改時區、精準鬧鐘權限改變
        }
    }
}

/** 讀選好的那幾天行程、發通知、用手機內建聲音唸出來，唸完就停 */
class DailyBriefService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            DailyBrief.log("按了停止")
            Graph.speaker.stop()
            job?.cancel()
            DailyBrief.playing.value = false
            stopSelf()
            return START_NOT_STICKY
        }
        DailyBrief.ensureChannels(this)
        startForeground(ONGOING_ID, ongoing(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        DailyBrief.cancelMissed(this)
        val force = intent?.getBooleanExtra(EXTRA_FORCE, false) == true
        if (job?.isActive == true) return START_NOT_STICKY
        DailyBrief.playing.value = true
        job = scope.launch {
            try {
                // 三天、每天最多 8 個行程，唸完約 2～3 分鐘；加上最多等 10 分鐘別的鬧鐘響完
                if (withTimeoutOrNull(18 * 60_000) { run(force) } == null) DailyBrief.log("超過 18 分鐘還沒唸完，停止")
            } catch (e: kotlinx.coroutines.CancellationException) {
                DailyBrief.log("被停止（通知的「停止」或服務被系統收掉）")
                throw e
            } catch (e: Exception) {
                DailyBrief.log("朗讀失敗：${e.javaClass.simpleName} ${e.message}")
            } finally {
                DailyBrief.playing.value = false
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun run(force: Boolean) {
        val s = Graph.settings
        val today = LocalDate.now()
        // 「現在唸一次」不管週末設定，方便試聽
        val dates = DailyBrief.dates(today, s.briefStart, s.briefDays, s.briefWeekend || force)
        if (dates.isEmpty()) { DailyBrief.log("今天是週末且設定週末不唸，不唸"); return }
        if (!CalendarReader.hasPermission(this)) {
            DailyBrief.log("沒有行事曆權限，只發通知")
            post("沒辦法唸行程", "語音總控還沒有讀取行事曆的權限。點這裡打開設定，到「每日行程提醒」按「允許」。")
            return
        }
        val brief = withContext(Dispatchers.IO) {
            CalendarBrief.composeDays(today, dates.map { it to CalendarReader.events(this@DailyBriefService, it, s.briefExcluded) })
        }
        val weather = if (s.briefWeather) weather(Graph.registry, today, dates) else emptyList()
        // 沒有行程又不唸空行程時，有天氣就只唸天氣
        val quietCalendar = brief.count == 0 && !s.briefWhenEmpty && !force
        DailyBrief.log("讀到 ${dates.joinToString("、")}：行程 ${brief.count} 個、天氣 ${weather.size} 段（要 ${if (s.briefWeather) DailyBrief.weatherCalls(today, dates).size else 0} 段）")
        if (quietCalendar && weather.isEmpty()) { DailyBrief.log("沒有行程、設定不唸空行程，也沒有天氣，不唸"); return }
        val head = if (dates.size == 1) "${CalendarBrief.dayWord(dates[0], today)}${CalendarBrief.dateWord(dates[0])}".trim()
        else dates.joinToString("、") { CalendarBrief.dayWord(it, today).ifEmpty { CalendarBrief.shortDate(it) } }
        val title = "$head：" + if (brief.count == 0) "沒有行程" else "${brief.count} 個行程"
        val lines = (if (quietCalendar) emptyList() else brief.lines.ifEmpty { listOf("沒有行程") }) + weather.map { "【天氣】$it" }
        post(title, lines.joinToString("\n"))
        val spoken = (listOfNotNull(brief.spoken.takeUnless { quietCalendar }) + weather).joinToString(" ")

        val audio = getSystemService(AudioManager::class.java)
        // 通話中不唸，只留通知
        if (audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION) { DailyBrief.log("通話中，只發通知不唸"); return }

        var attempt = 0
        while (true) {
            waitOtherAlarm(audio)
            // 搶「暫時獨占」焦點：唸的時候別的 APP 會暫停；被搶走（貪睡鬧鐘再響、來電）就停下來，等對方結束後從頭再唸
            val interrupted = java.util.concurrent.atomic.AtomicBoolean(false)
            val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setOnAudioFocusChangeListener { change ->
                    if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        interrupted.set(true)
                        DailyBrief.log("唸到一半被別的聲音搶走（$change），先停下來")
                        Graph.speaker.stop()
                    }
                }
                .build()
            val granted = audio.requestAudioFocus(focus)
            DailyBrief.log("開始唸（第 ${attempt + 1} 次，音訊焦點 ${if (granted == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) "取得" else "沒取得：$granted"}，${spoken.length} 字）")
            val t0 = System.currentTimeMillis()
            try {
                // 走鬧鐘音量：媒體音量常常調小，鬧鐘音量通常開最大（倬 2026-11-29）
                Graph.speaker.speak(spoken, s.speechRate, allowCloud = s.briefCloudVoice, waitMs = 10_000, alarm = true)
            } finally {
                audio.abandonAudioFocusRequest(focus)
            }
            val sec = (System.currentTimeMillis() - t0) / 1000
            if (!interrupted.get()) { DailyBrief.log("唸完（${sec} 秒）"); return }
            if (++attempt > DailyBrief.MAX_REPLAY) { DailyBrief.log("被打斷 ${attempt} 次，不再重唸（通知裡有全文）"); return }
        }
    }

    /** 別的 APP 在響鬧鐘或來電鈴聲時先等它停（最多 10 分鐘），停了再等 3 秒 */
    private suspend fun waitOtherAlarm(audio: AudioManager) {
        fun busy() = DailyBrief.otherAlarmPlaying(audio.activePlaybackConfigurations.map { it.audioAttributes.usage })
        if (!busy()) return
        DailyBrief.log("別的 APP 正在響鬧鐘，等它停下來再唸")
        val t0 = System.currentTimeMillis()
        while (busy() && System.currentTimeMillis() - t0 < DailyBrief.WAIT_ALARM_MAX_MS) kotlinx.coroutines.delay(1_000)
        DailyBrief.log(if (busy()) "等了 10 分鐘鬧鐘還在響，照樣開始唸" else "鬧鐘停了（等了 ${(System.currentTimeMillis() - t0) / 1000} 秒）")
        kotlinx.coroutines.delay(DailyBrief.AFTER_ALARM_MS)
    }

    /** 跟天氣 APP 要播報句；沒裝、沒回應或出錯就略過（只唸行程） */
    private suspend fun weather(registry: ToolRegistry, today: LocalDate, dates: List<LocalDate>): List<String> {
        val calls = DailyBrief.weatherCalls(today, dates)
        if (calls.isEmpty()) return emptyList()
        // 定時觸發時 APP 可能剛被叫起來，還沒掃描過其他 APP
        if (registry.resolve(DailyBrief.WEATHER_PKG, "weather_tomorrow")?.builtin != false) runCatching { registry.refresh() }
        return calls.mapNotNull { call ->
            val (action, params) = if (registry.resolve(DailyBrief.WEATHER_PKG, call.first) == null) DailyBrief.weatherFallback(call.first) ?: call else call
            val r = runCatching { registry.execute(DailyBrief.WEATHER_PKG, action, params) }.getOrNull()
            if (r?.ok == true) r.summary.trim().takeIf { it.isNotEmpty() }
            else { DailyBrief.log("天氣 $action 失敗：${r?.errorMessage ?: "沒有回應"}"); null }
        }
    }

    override fun onDestroy() {
        DailyBrief.playing.value = false
        scope.cancel()
        super.onDestroy()
    }

    private fun ongoing(): Notification {
        val stop = PendingIntent.getService(
            this, 1, Intent(this, DailyBriefService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val open = PendingIntent.getActivity(
            this, 5, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CH_PLAYING)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle("正在唸行程")
            .setContentText("按「停止」就不唸了；也可以打開語音總控按停止")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_stop), "停止", stop).build())
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            // 媒體樣式：通知收合時也直接顯示「停止」，不用先展開
            .setStyle(Notification.MediaStyle().setShowActionsInCompactView(0))
            // 自己一組：不跟語音總控其他通知收在一起，「停止」不用先展開群組
            .setGroup("brief_playing")
            .setOngoing(true)
            .build()
    }

    private fun post(title: String, text: String) {
        val open = PendingIntent.getActivity(
            this, 2, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        getSystemService(NotificationManager::class.java).notify(
            RESULT_ID,
            Notification.Builder(this, CH_RESULT)
                .setSmallIcon(R.drawable.ic_tile)
                .setContentTitle(title)
                .setContentText(text.lineSequence().firstOrNull().orEmpty())
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }

    companion object {
        const val EXTRA_FORCE = "force"
        const val ACTION_STOP = "tw.hoonsor.voicehub.BRIEF_STOP"
        const val CH_ONGOING_OLD = "brief_ongoing"
        const val CH_PLAYING = "brief_playing"
        const val CH_RESULT = "brief_result"
        private const val ONGOING_ID = 51
        private const val RESULT_ID = 52
        const val MISSED_ID = 53
    }
}
