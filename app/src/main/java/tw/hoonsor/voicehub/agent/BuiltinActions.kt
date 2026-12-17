package tw.hoonsor.voicehub.agent

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.Settings
import android.view.KeyEvent
import org.json.JSONArray
import tw.hoonsor.voicehub.assistant.AssistantLauncher
import tw.hoonsor.voicehub.assistant.LockLaunch
import tw.hoonsor.voicehub.assistant.VolumeGestureService
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 執行 [BuiltinCatalog] 的系統動作。每個動作都只用 Android 公開 API，不需要無障礙權限。
 * 會跳到其他 APP 的動作回傳 data.leavesApp=true，對話視窗可據此自動收起。
 */
class BuiltinActions(private val context: Context) {

    @Volatile private var torchOn = false

    /**
     * 追蹤手電筒實際狀態（從系統快速設定開關的也算），flashlight_toggle 才切得對。
     * 連相機服務要時間（模擬器上 1 秒以上），放到背景執行緒註冊，不擋 APP 啟動。
     */
    init {
        Thread({
            runCatching {
                context.getSystemService(CameraManager::class.java).registerTorchCallback(
                    object : CameraManager.TorchCallback() {
                        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) { torchOn = enabled }
                    },
                    android.os.Handler(android.os.Looper.getMainLooper()),
                )
            }
        }, "torch-watch").start()
    }

    fun execute(action: String, params: JSONObject, dryRun: Boolean): AgentResult {
        val spec = BuiltinCatalog.actions.firstOrNull { it.name == action }
            ?: return AgentResult.fail(AgentApi.NOT_FOUND, "沒有這個動作：$action")
        missingRequired(spec, params)?.let { return AgentResult.fail(AgentApi.INVALID_PARAMS, "缺少參數：$it") }
        if (dryRun) return AgentResult.ok("（試跑）會執行：${spec.title}")
        return try {
            when (action) {
                "app_list" -> appList(params.optString("query"))
                "app_open" -> appOpen(params.getString("name"))
                "alarm_set" -> alarmSet(params)
                "timer_set" -> timerSet(params)
                "phone_dial" -> phoneDial(params)
                "sms_draft" -> smsDraft(params)
                "map_navigate" -> mapNavigate(params)
                "web_search" -> webSearch(params.getString("query"))
                "url_open" -> urlOpen(params.getString("url"))
                "flashlight_set" -> flashlight(params.getBoolean("on"))
                "flashlight_toggle" -> flashlight(!torchOn)
                "volume_set" -> volumeSet(params.getString("stream"), params.getInt("percent"))
                "media_control" -> mediaControl(params.getString("command"))
                "settings_open" -> settingsOpen(params.getString("page"))
                "calendar_event_add" -> calendarAdd(params)
                "battery_status" -> battery()
                "calendar_agenda" -> calendarAgenda(params.optInt("day", 0).coerceIn(0, 20))
                "assistant_listen" -> assistantListen()
                "command_mode_on" -> commandMode(true)
                "command_mode_off" -> commandMode(false)
                "command_mode_toggle" -> commandMode(!tw.hoonsor.voicehub.command.CommandMode.on.value)
                "log_upload" -> logUpload()
                "overlay_list" -> Overlays.list(Overlays.IDS.map { overlayState(it) })
                "overlay_set" -> overlaySet(params)
                else -> AgentResult.fail(AgentApi.NOT_FOUND, "沒有這個動作：$action")
            }
        } catch (e: ActivityNotFoundException) {
            AgentResult.fail(AgentApi.NOT_FOUND, "手機上沒有能處理這件事的 APP")
        } catch (e: SecurityException) {
            AgentResult.fail(AgentApi.PERMISSION_DENIED, "權限不足：${e.message}")
        } catch (e: org.json.JSONException) {
            AgentResult.fail(AgentApi.INVALID_PARAMS, "參數格式錯誤：${e.message}")
        } catch (e: Exception) {
            AgentResult.fail(AgentApi.INTERNAL, "${e.javaClass.simpleName}：${e.message}")
        }
    }

    private fun missingRequired(spec: ActionSpec, params: JSONObject): String? {
        val req = spec.params.optJSONArray("required") ?: return null
        for (i in 0 until req.length()) {
            val k = req.optString(i)
            if (!params.has(k) || params.isNull(k) || params.optString(k).isBlank()) return k
        }
        return null
    }

    private fun leaves(summary: String, extra: JSONObject = JSONObject()) =
        AgentResult.ok(summary, extra.put("leavesApp", true))

    private fun start(intent: Intent) {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    // ---------- APP ----------

    fun launchableApps(): List<AppMatcher.Entry> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0)
            .map { AppMatcher.Entry(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .filter { it.packageName != context.packageName }
            .distinctBy { it.packageName }
            .sortedBy { it.label }
    }

    private fun appList(query: String): AgentResult {
        val all = launchableApps()
        val list = if (query.isBlank()) all else AppMatcher.rank(query, all).map { it.first }
        val names = JSONArray(list.take(80).map { it.label })
        val summary = when {
            list.isEmpty() -> "找不到符合「$query」的 APP"
            query.isBlank() -> "共有 ${all.size} 個 APP"
            else -> "找到 ${list.size} 個：" + list.take(5).joinToString("、") { it.label }
        }
        return AgentResult.ok(summary, JSONObject().put("apps", names).put("total", list.size))
    }

    private fun appOpen(name: String): AgentResult {
        return when (val m = AppMatcher.match(name, launchableApps())) {
            is AppMatcher.Match.One -> {
                val intent = context.packageManager.getLaunchIntentForPackage(m.entry.packageName)
                    ?: return AgentResult.fail(AgentApi.NOT_FOUND, "${m.entry.label} 無法直接開啟")
                start(intent)
                leaves("已開啟 ${m.entry.label}", JSONObject().put("package", m.entry.packageName))
            }
            is AppMatcher.Match.Many -> AgentResult.fail(
                AgentApi.AMBIGUOUS, "符合「$name」的 APP 不只一個",
                JSONObject().put("candidates", JSONArray(m.candidates.map { it.label })),
            )
            AppMatcher.Match.None -> AgentResult.fail(AgentApi.NOT_FOUND, "手機上找不到叫「$name」的 APP")
        }
    }

    // ---------- 時鐘 ----------

    private fun alarmSet(p: JSONObject): AgentResult {
        val h = p.getInt("hour")
        val m = p.getInt("minute")
        if (h !in 0..23 || m !in 0..59) return AgentResult.fail(AgentApi.INVALID_PARAMS, "時間不正確：$h:$m")
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, h)
            .putExtra(AlarmClock.EXTRA_MINUTES, m)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        p.optString("label").takeIf { it.isNotBlank() }?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        val days = p.optJSONArray("days")
        if (days != null && days.length() > 0) {
            // 1=週一…7=週日 → Calendar.SUNDAY(1)…SATURDAY(7)
            val cal = ArrayList((0 until days.length()).map { days.optInt(it) }.filter { it in 1..7 }.map { if (it == 7) 1 else it + 1 })
            intent.putExtra(AlarmClock.EXTRA_DAYS, cal)
        }
        start(intent)
        val label = p.optString("label").takeIf { it.isNotBlank() }?.let { "「$it」" }.orEmpty()
        return AgentResult.ok("已用系統時鐘設定 %02d:%02d 的鬧鐘%s".format(h, m, label))
    }

    private fun timerSet(p: JSONObject): AgentResult {
        val s = p.getInt("seconds")
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, s)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        p.optString("label").takeIf { it.isNotBlank() }?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        start(intent)
        return AgentResult.ok("已開始計時 ${durationText(s)}")
    }

    private fun durationText(s: Int): String = buildString {
        if (s >= 3600) append(s / 3600).append(" 小時 ")
        if (s % 3600 >= 60) append(s % 3600 / 60).append(" 分 ")
        if (s % 60 > 0) append(s % 60).append(" 秒")
    }.trim()

    // ---------- 通訊 ----------

    private fun resolveNumber(who: String): Pair<String, String>? {
        val digits = who.filter { it.isDigit() || it == '+' }
        if (digits.length >= 3 && digits.length >= who.count { !it.isWhitespace() } - 1) return who to digits
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("要用聯絡人名稱撥號，請先在健康檢查頁開啟聯絡人權限")
        }
        val uri = Uri.withAppendedPath(ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI, Uri.encode(who))
        context.contentResolver.query(
            uri,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            null, null, null,
        )?.use { c ->
            if (c.moveToFirst()) return c.getString(0) to c.getString(1)
        }
        return null
    }

    private fun phoneDial(p: JSONObject): AgentResult {
        val who = p.optString("number").ifBlank { p.optString("contact") }
        if (who.isBlank()) return AgentResult.fail(AgentApi.INVALID_PARAMS, "要打給誰？")
        val (name, number) = resolveNumber(who) ?: return AgentResult.fail(AgentApi.NOT_FOUND, "聯絡人裡找不到「$who」")
        start(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number))))
        return leaves("已打開撥號畫面：$name，請按撥出")
    }

    private fun smsDraft(p: JSONObject): AgentResult {
        val to = p.optString("to")
        val number = if (to.isBlank()) "" else resolveNumber(to)?.second
            ?: return AgentResult.fail(AgentApi.NOT_FOUND, "聯絡人裡找不到「$to」")
        start(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(number))).putExtra("sms_body", p.getString("body")))
        return leaves("已填好簡訊草稿，請確認後按傳送")
    }

    // ---------- 網路與地圖 ----------

    private fun mapNavigate(p: JSONObject): AgentResult {
        val said = p.getString("destination")
        // 「家」「公司」這類常用地點換成設定的實際地點
        val place = Places.resolve(said, Places.parse(tw.hoonsor.voicehub.Graph.settings.places))
        val dest = place ?: said
        // 沒指定就用設定的預設交通方式（預設機車）
        val wanted = p.optString("mode").ifBlank { tw.hoonsor.voicehub.Graph.settings.navMode }
        val mode = when (wanted) {
            "walking" -> "w"
            "bicycling" -> "b"
            "transit" -> "r"
            "motorcycle" -> "l" // Google 地圖的機車（兩輪車）模式
            else -> "d"
        }
        val nav = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${Uri.encode(dest)}&mode=$mode"))
        try {
            start(nav)
        } catch (e: ActivityNotFoundException) {
            start(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(dest)}")))
        }
        val how = mapOf("walking" to "走路", "bicycling" to "騎腳踏車", "transit" to "搭大眾運輸", "motorcycle" to "騎機車", "driving" to "開車")[wanted] ?: "開車"
        return leaves(if (place != null) "開始導航到${Places.key(said)}（$place，$how）" else "開始導航到 $dest（$how）")
    }

    private fun webSearch(q: String): AgentResult {
        try {
            start(Intent(Intent.ACTION_WEB_SEARCH).putExtra(android.app.SearchManager.QUERY, q))
        } catch (e: ActivityNotFoundException) {
            start(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(q))))
        }
        return leaves("已搜尋「$q」")
    }

    private fun urlOpen(url: String): AgentResult {
        val u = if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://").containsMatchIn(url)) url else "https://$url"
        start(Intent(Intent.ACTION_VIEW, Uri.parse(u)))
        return leaves("已開啟 $u")
    }

    // ---------- 硬體 ----------

    private fun flashlight(on: Boolean): AgentResult {
        val cm = context.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            ?: return AgentResult.fail(AgentApi.NOT_FOUND, "這支手機沒有閃光燈")
        cm.setTorchMode(id, on)
        val was = torchOn
        torchOn = on
        return AgentResult.ok(
            if (on) "手電筒已打開" else "手電筒已關閉",
            undo = JSONObject().put("action", "flashlight_set").put("params", JSONObject().put("on", was)),
        )
    }

    private fun volumeSet(stream: String, percent: Int): AgentResult {
        val am = context.getSystemService(AudioManager::class.java)
        val type = when (stream) {
            "ring" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            "notification" -> AudioManager.STREAM_NOTIFICATION
            else -> AudioManager.STREAM_MUSIC
        }
        val max = am.getStreamMaxVolume(type)
        val before = am.getStreamVolume(type)
        val target = VolumeSteps.target(max, percent)
        val name = mapOf("media" to "媒體", "ring" to "鈴聲", "alarm" to "鬧鐘", "notification" to "通知")[stream] ?: "媒體"
        val out = outputName(am)
        // 自己調音量的變化不能被當成音量鍵手勢（連續調高會誤叫出語音總控）
        VolumeGestureService.ignoreSelfAdjust(3_000)
        runCatching { am.setStreamVolume(type, target, 0) }
            .onFailure { return AgentResult.fail(AgentApi.INTERNAL, "系統不允許調整${name}音量（${it.javaClass.simpleName}）") }
        var after = am.getStreamVolume(type)
        var how = "直接設定"
        // ColorOS 接藍牙耳機時會不理會直接設定（2026-12-06 倬實機：停在 21%），改成像按音量鍵一樣一格一格調
        if (!VolumeSteps.closeEnough(after, target, max)) {
            how = "一格一格調"
            val dir = if (target > after) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
            var stuck = 0
            for (i in 0 until VolumeSteps.MAX_STEPS) {
                val prev = after
                runCatching { am.adjustStreamVolume(type, dir, 0) }
                after = am.getStreamVolume(type)
                if (VolumeSteps.reached(after, target, dir > 0)) break
                if (after == prev) { if (++stuck >= 2) break } else stuck = 0
            }
        }
        // 顯示系統音量條，讓倬看得到結果
        runCatching { am.adjustStreamVolume(type, AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI) }
        val now = if (max == 0) 0 else after * 100 / max
        VolumeGestureService.log("[音量] ${name}調到 $percent%：最大 $max、原本 $before、目標 $target、結果 $after（$how，輸出：$out，固定音量：${am.isVolumeFixed}）")
        if (!VolumeSteps.closeEnough(after, target, max)) {
            return AgentResult.fail(
                AgentApi.INTERNAL,
                if (after == before) "${name}音量沒有變（還是 $now%，輸出到$out），系統不接受調整，請用音量鍵調"
                else "${name}音量只調到 $now%，系統沒有完全套用（目標 $percent%，輸出到$out）",
            )
        }
        return AgentResult.ok(
            "${name}音量已調到 $now%",
            undo = JSONObject().put("action", "volume_set")
                .put("params", JSONObject().put("stream", stream).put("percent", if (max == 0) 0 else before * 100 / max)),
        )
    }

    /** 媒體聲音現在從哪裡出來（藍牙、耳機、喇叭），寫進紀錄方便排查 */
    private fun outputName(am: AudioManager): String = runCatching {
        val types = if (android.os.Build.VERSION.SDK_INT >= 33) {
            am.getAudioDevicesForAttributes(
                android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).build(),
            ).map { it.type }
        } else emptyList()
        VolumeSteps.outputLabel(types)
    }.getOrDefault("不明")

    private fun mediaControl(cmd: String): AgentResult {
        val am = context.getSystemService(AudioManager::class.java)
        val code = when (cmd) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        val text = mapOf("play" to "繼續播放", "pause" to "已暫停", "next" to "下一首", "previous" to "上一首")[cmd] ?: "已切換播放"
        return AgentResult.ok(text)
    }

    private fun settingsOpen(page: String): AgentResult {
        val action = when (page) {
            "wifi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "display" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound" -> Settings.ACTION_SOUND_SETTINGS
            "battery" -> Intent.ACTION_POWER_USAGE_SUMMARY
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "apps" -> Settings.ACTION_APPLICATION_SETTINGS
            "notifications" -> Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS
            "data" -> Settings.ACTION_DATA_USAGE_SETTINGS
            "airplane" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
            "date" -> Settings.ACTION_DATE_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        try {
            start(Intent(action))
        } catch (e: ActivityNotFoundException) {
            start(Intent(Settings.ACTION_SETTINGS))
        }
        return leaves("已打開設定")
    }

    private fun calendarAdd(p: JSONObject): AgentResult {
        val zone = ZoneId.systemDefault()
        val start = runCatching { LocalDateTime.parse(p.getString("start").take(16)) }.getOrNull()
            ?: return AgentResult.fail(AgentApi.INVALID_PARAMS, "開始時間格式錯誤：${p.optString("start")}")
        val end = p.optString("end").takeIf { it.isNotBlank() }?.let { runCatching { LocalDateTime.parse(it.take(16)) }.getOrNull() }
            ?: start.plusHours(1)
        val intent = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, p.getString("title"))
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start.atZone(zone).toInstant().toEpochMilli())
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end.atZone(zone).toInstant().toEpochMilli())
            .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, p.optBoolean("allDay", false))
        p.optString("location").takeIf { it.isNotBlank() }?.let { intent.putExtra(CalendarContract.Events.EVENT_LOCATION, it) }
        start(intent)
        return leaves("已打開行事曆新增畫面，請確認後按儲存")
    }

    private fun calendarAgenda(day: Int): AgentResult {
        if (!tw.hoonsor.voicehub.calendar.CalendarReader.hasPermission(context)) {
            return AgentResult.fail(AgentApi.PERMISSION_DENIED, "還沒允許讀取行事曆，請到 語音總控 › 設定 › 每日行程提醒 按「允許」")
        }
        val today = java.time.LocalDate.now()
        val date = today.plusDays(day.toLong())
        val events = tw.hoonsor.voicehub.calendar.CalendarReader.events(context, date, tw.hoonsor.voicehub.Graph.settings.briefExcluded)
        val b = tw.hoonsor.voicehub.calendar.CalendarBrief.compose(date, today, events)
        return AgentResult.ok(b.spoken, JSONObject().put("count", b.count))
    }

    /**
     * 其他 APP（手指鍵盤手勢）叫出對話畫面：和音量鍵手勢、喚醒詞走同一條路（AssistantLauncher），
     * 鎖定時同樣看「鎖定時叫出」設定；點亮螢幕與解鎖由 AssistantActivity 處理。結果記進偵測紀錄。
     */
    private fun assistantListen(): AgentResult {
        val log = { msg: String -> VolumeGestureService.log("[其他 APP] $msg") }
        if (!LockLaunch.allowed(context)) {
            log("要求叫出語音總控，但螢幕鎖定中、設定為不叫出")
            return AgentResult.fail(AgentApi.PERMISSION_DENIED, "螢幕鎖定中，「鎖定時叫出」設定為不叫出（語音總控 設定可改）")
        }
        val how = AssistantLauncher.launch(context, log)
        log("叫出語音總控（$how）")
        return AgentResult.ok("已叫出語音總控", JSONObject().put("channel", how))
    }

    /** 指令模式開關：開啟要經過前景跳板畫面才拿得到麥克風（Android 14 起） */
    private fun commandMode(on: Boolean): AgentResult {
        val cm = tw.hoonsor.voicehub.command.CommandMode
        if (!on) {
            if (!cm.on.value) return AgentResult.ok("指令模式本來就是關的")
            android.os.Handler(android.os.Looper.getMainLooper()).post { cm.stop(context) }
            cm.log("其他 APP 或對話要求關閉")
            return AgentResult.ok("已關閉指令模式")
        }
        if (cm.on.value) return AgentResult.ok("指令模式已經開著")
        // 加上層視窗要在主執行緒；從對話（主執行緒）呼叫時直接做，從其他 APP（Binder 執行緒）呼叫時等主執行緒做完
        var how: String? = null
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) how = cm.requestOn(context) else {
            val latch = java.util.concurrent.CountDownLatch(1)
            android.os.Handler(android.os.Looper.getMainLooper()).post { how = cm.requestOn(context); latch.countDown() }
            latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
        }
        cm.log("要求開啟（${how ?: "沒有通道"}）")
        return if (how == null) AgentResult.fail(AgentApi.UNAVAILABLE, "沒辦法從背景開啟指令模式：請打開語音總控的無障礙服務，或允許「顯示在其他應用程式上層」")
        // leavesApp：在對話裡開啟時，唸完就收起對話視窗，指令模式才會開始聽（對話畫面開著時麥克風讓給對話）
        else AgentResult.ok("已開啟指令模式", JSONObject().put("channel", how).put("leavesApp", true))
    }

    // ---------- 浮動視窗開關（overlay_list／overlay_set，給桌面儀表板） ----------
    // 這兩個動作不在主執行緒執行（BuiltinCatalog.OFF_MAIN）：加或移除視窗用 onMain 切過去並等結果

    /** 在主執行緒執行並等結果（最多 [timeoutMs]）；本來就在主執行緒就直接做。逾時回 null */
    private fun <T> onMain(timeoutMs: Long = 2_000, block: () -> T): T? {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return block()
        var out: T? = null
        val latch = java.util.concurrent.CountDownLatch(1)
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            try { out = block() } finally { latch.countDown() }
        }
        latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        return out
    }

    private fun overlayState(id: String): Overlays.State {
        val canDraw = android.provider.Settings.canDrawOverlays(context)
        return when (id) {
            Overlays.PANEL -> Overlays.State(
                id, tw.hoonsor.voicehub.panel.PanelControl.showing.value, canDraw,
                if (canDraw) "" else "要允許語音總控「顯示在其他應用程式上層」（系統設定 › 應用程式 › 語音總控）",
            )
            else -> {
                // 指令模式從背景開要經過跳板畫面：無障礙服務或上層視窗權限擇一，另外要麥克風
                val channel = tw.hoonsor.voicehub.assistant.VolumeAccessibilityService.instance != null || canDraw
                val mic = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                val reason = listOfNotNull(
                    if (channel) null else "打開語音總控的無障礙服務，或允許「顯示在其他應用程式上層」",
                    if (mic) null else "允許語音總控使用麥克風（打開語音總控開一次指令模式會詢問）",
                ).joinToString("；")
                Overlays.State(id, tw.hoonsor.voicehub.command.CommandMode.on.value, channel && mic, if (reason.isEmpty()) "" else "要先$reason")
            }
        }
    }

    private fun overlaySet(params: JSONObject): AgentResult {
        val plan = Overlays.plan(params) { overlayState(it) }
        if (plan is Overlays.Plan.Done) return plan.result
        val (id, on) = plan as Overlays.Plan.Change
        return when (id) {
            Overlays.PANEL -> {
                val pc = tw.hoonsor.voicehub.panel.PanelControl
                // canDraw 已在 plan 檢查過，start 不會跳出授權頁
                val shown = onMain { if (on) pc.start(context) else pc.stop(context); pc.showing.value } ?: pc.showing.value
                runCatching { tw.hoonsor.log.HLog.i("Overlay", "其他 APP（儀表板）要求${if (on) "開啟" else "關閉"}按鈕面板，結果：${if (shown) "開著" else "關著"}") }
                Overlays.changed(id, on, shown)
            }
            else -> {
                val cm = tw.hoonsor.voicehub.command.CommandMode
                if (!on) {
                    onMain { cm.stop(context) }
                    cm.log("其他 APP（儀表板）要求關閉")
                    return Overlays.changed(id, false, cm.on.value)
                }
                val how = onMain { cm.requestOn(context) }
                cm.log("其他 APP（儀表板）要求開啟（${how ?: "沒有通道"}）")
                if (how == null) return AgentResult.fail(AgentApi.PERMISSION_DENIED, "沒辦法從背景開啟指令模式：請打開語音總控的無障礙服務，或允許「顯示在其他應用程式上層」")
                // 服務由跳板畫面啟動，等它真的開起來（最多 1.5 秒），回傳真實狀態；還沒起來時 data.pending=true
                if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
                    val until = System.currentTimeMillis() + 1_500
                    while (!cm.on.value && System.currentTimeMillis() < until) Thread.sleep(50)
                }
                Overlays.changed(id, true, cm.on.value)
            }
        }
    }

    /** 內建動作在主執行緒執行，上傳（要讀 logcat、寫檔）放背景，不等結果 */
    private fun logUpload(): AgentResult {
        tw.hoonsor.log.HLog.uploadAsync(context, tw.hoonsor.log.HLog.REASON_VOICE, null)
        return AgentResult.ok("好，正在把語音總控的 Log 傳上去，Dropsync 同步後電腦就看得到。")
    }

    private fun battery(): AgentResult {
        val bm = context.getSystemService(BatteryManager::class.java)
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = bm.isCharging
        return AgentResult.ok(
            "電量 $pct%" + if (charging) "，充電中" else "",
            JSONObject().put("percent", pct).put("charging", charging),
        )
    }
}
