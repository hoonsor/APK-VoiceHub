package tw.hoonsor.voicehub.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import tw.hoonsor.voicehub.Graph
import tw.hoonsor.voicehub.assistant.LockLaunch
import tw.hoonsor.voicehub.ui.theme.C
import tw.hoonsor.voicehub.wake.WakeFeature
import tw.hoonsor.voicehub.wake.WakePreset
import tw.hoonsor.voicehub.wake.WakeSensitivity

/** 喚醒詞（只有 LAB 版顯示）：開關、只在充電時、喚醒詞、靈敏度、狀態、偵測紀錄。選了立刻生效 */
@Composable
internal fun WakeWordCard() {
    val ctx = LocalContext.current
    val s = Graph.settings
    var on by remember { mutableStateOf(s.wakeEnabled) }
    var charging by remember { mutableStateOf(s.wakeChargingOnly) }
    var preset by remember { mutableStateOf(WakePreset.of(s.wakePreset).name) }
    var sensitivity by remember { mutableStateOf(WakeSensitivity.of(s.wakeSensitivity).name) }
    val status by WakeFeature.status.collectAsStateWithLifecycle()
    val log by WakeFeature.log.collectAsStateWithLifecycle()
    val diag by WakeFeature.diag.collectAsStateWithLifecycle()
    // 卡片看得到時才做診斷（多一個寬鬆偵測、回報音量），離開設定頁就停，不多耗電
    DisposableEffect(Unit) {
        WakeFeature.diagnose = true
        onDispose { WakeFeature.diagnose = false }
    }

    fun apply() {
        // 換喚醒詞、門檻要重開聆聽：先關再依設定開
        if (s.wakeEnabled) {
            s.wakeEnabled = false
            WakeFeature.sync(ctx)
            s.wakeEnabled = true
        }
        WakeFeature.sync(ctx)
    }

    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { apply() }
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { apply() }

    Card {
        ToggleRow("說喚醒詞叫出語音總控", "麥克風會一直開著聽（只在手機上辨識，不錄音存檔、不連網），狀態列會有麥克風燈號與常駐通知", on) {
            on = it
            s.wakeEnabled = it
            when {
                it && ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                    askMic.launch(Manifest.permission.RECORD_AUDIO)
                it && Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED ->
                    askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
                else -> apply()
            }
        }
        ToggleRow("只在充電時聽", "建議開著：放在桌上、車上充電時才聽，拔掉電源就自動停", charging) {
            charging = it
            s.wakeChargingOnly = it
            apply()
        }
        Text("喚醒詞", color = C.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 6.dp, bottom = 8.dp))
        ChipRow(WakePreset.entries.map { it.name to it.label }, preset) {
            preset = it
            s.wakePreset = it
            apply()
        }
        Text(WakePreset.of(preset).note, color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
        Text("靈敏度", color = C.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 10.dp, bottom = 8.dp))
        ChipRow(WakeSensitivity.entries.map { it.name to it.label }, sensitivity) {
            sensitivity = it
            s.wakeSensitivity = it
            apply()
        }
        Text(
            "常常叫不醒就調高，常常自己跳出來就調低。停在這一頁時下面會顯示麥克風音量，偵測紀錄也會多記「差一點」：差一點很多就調高靈敏度；音量常常偏小就離手機近一點。手機重新開機後，要打開語音總控一次才會開始聽。",
            color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp),
        )
        LockLaunchRow()
        if (on) {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(if (status.startsWith("聆聽中")) true else if (status.contains("失敗") || status.contains("無法") || status.contains("沒有")) false else null)
                Spacer(Modifier.size(8.dp))
                Text(status, color = C.text, style = MaterialTheme.typography.bodyMedium)
            }
            if (diag.isNotEmpty()) Text(diag, color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
            Text("偵測紀錄（用來看誤觸多不多）", color = C.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
            if (log.isEmpty()) {
                Text("還沒有偵測到喚醒詞", color = C.muted, style = MaterialTheme.typography.bodyMedium)
            } else {
                log.take(10).forEach { Text(it, color = C.muted, style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
}

/** 螢幕鎖定時要不要叫出（音量鍵手勢、喚醒詞共用一個設定，兩張卡片都放，改一邊兩邊都生效） */
@Composable
internal fun LockLaunchRow() {
    var mode by remember { mutableStateOf(LockLaunch.current().name) }
    Text("螢幕鎖定時", color = C.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 10.dp, bottom = 8.dp))
    ChipRow(LockLaunch.entries.map { it.name to it.label }, mode) {
        mode = it
        Graph.settings.lockLaunch = it
    }
    Text(LockLaunch.of(mode).note, color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
}
