package tw.hoonsor.voicehub.ui

import android.Manifest
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.provider.Settings as SysSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import tw.hoonsor.voicehub.Graph
import tw.hoonsor.voicehub.R
import tw.hoonsor.voicehub.command.CommandEngine
import tw.hoonsor.voicehub.command.CommandMode
import tw.hoonsor.voicehub.command.CommandTileService
import tw.hoonsor.voicehub.command.OfflineAsr
import tw.hoonsor.voicehub.ui.theme.C

/** 指令模式（F32）：開關、辨識方式、權限、加到快速設定。選了立刻生效，不用按儲存。 */
@Composable
fun CommandModeCard() {
    val ctx = LocalContext.current
    val s = Graph.settings
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    val on by CommandMode.on.collectAsState()
    val status by CommandMode.status.collectAsState()
    val mic = remember(tick) { ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
    val overlay = remember(tick) { SysSettings.canDrawOverlays(ctx) }
    var engine by remember { mutableStateOf(CommandEngine.of(s.commandEngine)) }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        tick++
        if (ok) CommandMode.startForeground(ctx)
    }

    Card {
        ToggleRow(
            "指令模式",
            "畫面上方包住鏡頭孔的膠囊，背景一直收音；聽到明確指令直接執行（只做安全可復原的動作），查行程這類查詢會唸出結果，其餘不出聲，膠囊顯示聽到的中文與結果：綠＝成功、琥珀＝不是指令、紅＝失敗、暗黃＝要確認沒做、灰＝暫停。點膠囊看最後一句或關閉",
            on,
        ) {
            if (it) {
                if (!mic) askMic.launch(Manifest.permission.RECORD_AUDIO) else CommandMode.startForeground(ctx)
            } else CommandMode.stop(ctx)
        }
        Text("狀態：$status", color = if (on) C.ok else C.muted, style = MaterialTheme.typography.bodyMedium)
        var speak by remember { mutableStateOf(s.commandSpeak) }
        ToggleRow("唸出查詢結果", "說「唸今日行程」這類查詢時把結果唸出來（用手機內建語音，唸的時候不收音）；關掉只在膠囊顯示文字", speak) {
            speak = it; s.commandSpeak = it
        }
        CapsuleNudgeRow()
        Text("辨識方式", color = C.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp))
        ChipRow(CommandEngine.entries.map { it.name to it.label }, engine.name) {
            engine = CommandEngine.valueOf(it)
            s.commandEngine = it
        }
        Text(engine.note, color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
        if (!OfflineAsr.available) {
            Text(
                if (engine == CommandEngine.OFFLINE_ONLY) "正式版還沒有離線辨識（目前只在 LAB 版），選「只用離線」不會有反應。" else "正式版還沒有離線辨識：線上連不上時這句就略過。",
                color = C.warn, style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (engine == CommandEngine.ONLINE_FIRST && !s.hasGroq) {
            Text("還沒設定 Groq key：會直接用離線辨識。", color = C.warn, style = MaterialTheme.typography.bodyMedium)
        }
        HelpText("只有「先線上」轉出來的句子會再問 AI（例如「新增待辦明天買牛奶」）；只用離線時只認得固定句型：方格點擊、音量、手電筒、媒體播放、計時、開 APP（中文名稱）。說「嘿賈維斯」照樣叫出對話畫面；說「關閉指令模式」就關。", Modifier.padding(top = 6.dp),
        )
        Spacer(Modifier.height(8.dp))
        if (!mic) Text("需要麥克風權限（開啟時會問）。", color = C.warn, style = MaterialTheme.typography.bodyMedium)
        if (!overlay) {
            Text("沒有「顯示在其他應用程式上層」權限：沒開無障礙服務時看不到膠囊，手指鍵盤也沒辦法從背景開啟。", color = C.warn, style = MaterialTheme.typography.bodyMedium)
            OutlineButton("去開啟上層顯示") {
                ctx.startActivity(Intent(SysSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            Spacer(Modifier.height(6.dp))
            OutlineButton("加到快速設定") {
                ctx.getSystemService(StatusBarManager::class.java).requestAddTileService(
                    ComponentName(ctx, CommandTileService::class.java), "指令模式",
                    Icon.createWithResource(ctx, R.drawable.ic_tile), ctx.mainExecutor,
                ) { tick++ }
            }
            Text("加好後下拉通知欄就有「指令模式」磚，點一下開或關。手指鍵盤可綁「開啟／關閉／切換指令模式」。", color = C.dim, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** 膠囊位置微調（dp）：ColorOS 回報的鏡頭孔位置不準時用；改完馬上重排 */
@Composable
private fun CapsuleNudgeRow() {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("command_capsule", android.content.Context.MODE_PRIVATE) }
    var dx by remember { mutableIntStateOf(prefs.getInt("dx", 0)) }
    var dy by remember { mutableIntStateOf(prefs.getInt("dy", 0)) }
    fun save(x: Int, y: Int) {
        dx = x.coerceIn(-200, 200); dy = y.coerceIn(-60, 60)
        prefs.edit().putInt("dx", dx).putInt("dy", dy).apply()
        tw.hoonsor.voicehub.command.CommandService.instance?.relayoutIndicator()
    }
    Text("膠囊位置微調（沒對準鏡頭孔時用）：左右 $dx、上下 $dy", color = C.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp))
    androidx.compose.foundation.layout.Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
        OutlineButton("上") { save(dx, dy - 1) }
        OutlineButton("下") { save(dx, dy + 1) }
        OutlineButton("左") { save(dx - 1, dy) }
        OutlineButton("右") { save(dx + 1, dy) }
        OutlineButton("重設") { save(0, 0) }
    }
}
