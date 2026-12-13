package tw.hoonsor.voicehub.ui

import android.Manifest
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings as SysSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import tw.hoonsor.voicehub.Graph
import tw.hoonsor.voicehub.calendar.CalendarReader
import tw.hoonsor.voicehub.calendar.CalendarWriter
import tw.hoonsor.voicehub.calendar.DailyBrief
import tw.hoonsor.voicehub.ui.theme.C
import java.time.format.DateTimeFormatter

/** 每日行程提醒：開關、時間、從哪天起唸幾天、要唸哪些行事曆、權限狀態、立即試唸。選了立刻生效，不用按儲存。 */
@Composable
fun DailyBriefCard() {
    val ctx = LocalContext.current
    val s = Graph.settings
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    val askCalendarLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }
    // 讀取與修改一起要：查行程、每天提醒要讀；用說的新增、改時間、刪除要寫
    val askCalendar = { askCalendarLauncher.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)) }
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val granted = remember(tick) { CalendarReader.hasPermission(ctx) }
    val notify = remember(tick) { Build.VERSION.SDK_INT < 33 || ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED }
    val exact = remember(tick) { DailyBrief.canExact(ctx) }
    val battery = remember(tick) { ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName) }
    val canWrite = remember(tick) { CalendarWriter.canWrite(ctx) }
    val calendars = remember(tick, granted) { runCatching { CalendarReader.calendars(ctx) }.getOrDefault(emptyList()) }
    val writable = remember(tick, granted, canWrite) { runCatching { CalendarWriter.writable(ctx) }.getOrDefault(emptyList()) }
    var writeId by remember { mutableStateOf(s.calWriteId) }

    var on by remember { mutableStateOf(s.briefEnabled) }
    var minute by remember { mutableIntStateOf(s.briefMinute) }
    var weekendMinute by remember { mutableIntStateOf(s.briefWeekendMinute) }
    var start by remember { mutableIntStateOf(s.briefStart) }
    var days by remember { mutableIntStateOf(s.briefDays) }
    var weekend by remember { mutableStateOf(s.briefWeekend) }
    var empty by remember { mutableStateOf(s.briefWhenEmpty) }
    var cloud by remember { mutableStateOf(s.briefCloudVoice) }
    var weatherOn by remember { mutableStateOf(s.briefWeather) }
    val weatherApp = remember(tick) { DailyBrief.weatherInstalled(ctx) }
    var excluded by remember { mutableStateOf(s.briefExcluded) }
    var next by remember { mutableStateOf(if (s.briefEnabled) DailyBrief.sync(ctx) else null) }
    val playing by DailyBrief.playing.collectAsState()
    // 最近 7 天被 ColorOS 電池管理強制關閉：被關掉時排好的播報會被清掉（倬 2026-12-07 早上沒唸）
    val kills = remember(tick) { DailyBrief.batteryKills(DailyBrief.exits(ctx), System.currentTimeMillis()) }

    fun resync() { next = DailyBrief.sync(ctx) }

    Card {
        ToggleRow("每天定時唸行程", "到了設定的時間，用手機內建聲音唸出選好的那幾天行事曆，並留一則通知", on) {
            on = it
            s.briefEnabled = it
            if (it && !granted) askCalendar()
            else if (it && !notify && Build.VERSION.SDK_INT >= 33) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
            resync()
        }
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (weekendMinute >= 0) "平日（一～五）" else "提醒時間", color = C.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            OutlineButton("%02d:%02d".format(minute / 60, minute % 60)) {
                TimePickerDialog(ctx, { _, h, m ->
                    minute = h * 60 + m
                    s.briefMinute = minute
                    resync()
                }, minute / 60, minute % 60, true).show()
            }
        }
        ToggleRow("星期六、日另外設時間", "週末會晚起：星期六、日照這裡的時間唸，平日不受影響", weekendMinute >= 0) { on ->
            weekendMinute = if (on) (minute + 120).coerceAtMost(24 * 60 - 1).let { if (minute >= 12 * 60) minute else it } else -1
            s.briefWeekendMinute = weekendMinute
            resync()
        }
        if (weekendMinute >= 0) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("星期六、日", color = C.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                OutlineButton("%02d:%02d".format(weekendMinute / 60, weekendMinute % 60)) {
                    TimePickerDialog(ctx, { _, h, m ->
                        weekendMinute = h * 60 + m
                        s.briefWeekendMinute = weekendMinute
                        resync()
                    }, weekendMinute / 60, weekendMinute % 60, true).show()
                }
            }
        }
        Text("從哪天開始唸", color = C.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp))
        ChipRow(listOf("0" to "今天", "1" to "明天"), start.toString()) { start = it.toInt(); s.briefStart = start }
        Text("唸幾天", color = C.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp))
        ChipRow((1..DailyBrief.MAX_DAYS).map { "$it" to "$it 天" }, days.toString()) { days = it.toInt(); s.briefDays = days }
        Text("會唸：" + DailyBrief.rangeWord(start, days), color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
        if (start == 0 && minute >= 18 * 60) {
            Text("提醒時間在晚上，「今天」大多已經過了；晚上唸建議從明天開始。", color = C.warn, style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(6.dp))
        ToggleRow("週末也唸", "關掉時，星期六、日的行程不唸；要唸的日子都是週末就不出聲", weekend) { weekend = it; s.briefWeekend = it }
        ToggleRow("沒有行程也唸", "關掉時，要唸的日子都沒有行程就不唸行程（有開天氣就只唸天氣）", empty) { empty = it; s.briefWhenEmpty = it }
        ToggleRow(
            "一起唸天氣",
            "行程唸完接著唸倬的天氣的播報：唸到今天時唸今天從現在到晚上、唸到明天時唸明天天氣（上班日查學校、其他查家）。天氣 APP 沒回應就只唸行程",
            weatherOn,
        ) { weatherOn = it; s.briefWeather = it }
        if (weatherOn && !weatherApp) Text("手機上沒有倬的天氣，不會唸天氣。", color = C.warn, style = MaterialTheme.typography.bodyMedium)
        ToggleRow("用 MiniMax 雲端聲音唸", "比較自然，但行程內容會送到 MiniMax 國際版；有學校或人事行程時請保持關閉", cloud) { cloud = it; s.briefCloudVoice = it }
        if (cloud) Text("⚠ 行程標題可能有人名或公務內容，送雲端前不會去識別化。", color = C.warn, style = MaterialTheme.typography.bodyMedium)

        if (on) {
            Spacer(Modifier.height(10.dp))
            StatusLine(granted, if (granted) "已允許讀取行事曆" else "還沒允許讀取行事曆：不會唸")
            StatusLine(exact, if (exact) "可以準時觸發" else "沒有精準鬧鐘權限：可能晚幾分鐘")
            StatusLine(battery, if (battery) "電池不限制" else "電池最佳化中：ColorOS 可能擋掉定時提醒")
            StatusLine(notify, if (notify) "可以發通知" else "沒有通知權限：只唸不留通知")
            next?.let {
                Text("下一次：" + it.format(DateTimeFormatter.ofPattern("M/d HH:mm")), color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
            }
            if (kills.isNotEmpty()) {
                Text(
                    "⚠ 最近 7 天被手機的電池管理強制關閉 ${kills.size} 次（最近一次 ${DailyBrief.hhmm(kills.first().timeMs)}）。" +
                        "被關掉時排好的播報會跟著被清掉，要等你打開 APP 才會重排；打開時若今天的播報沒唸到，會發通知讓你按「現在唸」補唸。",
                    color = C.warn, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp),
                )
                HelpText("要避免：按「APP 資訊」，在「耗電」或「電池」裡把語音總控設成允許背景執行、允許自動啟動（ColorOS 各版名稱不同）。", Modifier.padding(top = 2.dp),
                )
            }
        }
        Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!granted || !canWrite) OutlineButton("允許行事曆權限", primary = true) { askCalendar() }
            if (playing) OutlineButton("停止", icon = Glyph.Cross, primary = true) { DailyBrief.stop(ctx) }
            else if (granted) OutlineButton("現在唸一次", primary = true) { DailyBrief.runNow(ctx) }
            if (on && kills.isNotEmpty()) OutlineButton("APP 資訊") {
                runCatching {
                    ctx.startActivity(Intent(SysSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            if (on && !battery) OutlineButton("電池不限制") {
                runCatching {
                    ctx.startActivity(Intent(SysSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            if (on && !exact) OutlineButton("允許精準鬧鐘") {
                runCatching {
                    ctx.startActivity(Intent(SysSettings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
        }

        if (granted) {
            Text("要唸的行事曆", color = C.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 12.dp))
            if (calendars.isEmpty()) {
                Text("手機上沒有同步的行事曆。請先在 設定 › 帳號 加入 Google 帳號，並在 Google 日曆 APP 打開共享行事曆的同步。", color = C.dim, style = MaterialTheme.typography.bodyMedium)
            }
            calendars.forEach { c ->
                val desc = c.account + if (!c.visible) "（在 Google 日曆裡隱藏中，不會唸）" else ""
                ToggleRow(c.name.ifBlank { "（沒有名稱）" }, desc, c.id !in excluded) { want ->
                    excluded = if (want) excluded - c.id else excluded + c.id
                    s.briefExcluded = excluded
                }
            }
        }
        if (granted) {
            Text("用說的新增行程時寫到", color = C.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 12.dp))
            if (!canWrite) {
                Text("還沒允許修改行事曆：按上面的「允許行事曆權限」。", color = C.dim, style = MaterialTheme.typography.bodyMedium)
            } else if (writable.isEmpty()) {
                Text("沒有可以寫入的行事曆（別人共享給你的，要有「變更活動」權限才能寫）。", color = C.dim, style = MaterialTheme.typography.bodyMedium)
            }
            val current = writable.firstOrNull { it.id == writeId } ?: writable.firstOrNull { it.primary } ?: writable.firstOrNull()
            writable.forEach { c ->
                ToggleRow(c.name.ifBlank { "（沒有名稱）" }, c.account, c.id == current?.id) { want ->
                    if (want) { writeId = c.id; s.calWriteId = c.id }
                }
            }
            HelpText("說「行事曆新增明天下午兩點考績會」「把明天的考績會改到三點」「取消後天的朝會」，會先唸給你確認，說「確定」才寫入。句子在手機上解析，不送 AI。說「加到學校行事曆」可以指定行事曆。", Modifier.padding(top = 4.dp),
            )
        }
        HelpText("共享給這支手機上帳號的行事曆，要在 Google 日曆 APP › 設定 › 該行事曆 › 打開「同步」才讀得到。行程只在手機上整理，不會送給 AI。說「明天有什麼行程」「下週三有什麼活動」也可以隨時查。", Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun StatusLine(ok: Boolean, text: String) {
    Row(Modifier.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        StatusDot(ok)
        Spacer(Modifier.size(8.dp))
        Text(text, color = C.text, style = MaterialTheme.typography.bodyMedium)
    }
}
