package tw.hoonsor.voicehub.ui

import android.app.Activity
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import tw.hoonsor.log.HLog
import tw.hoonsor.voicehub.ui.theme.C

/**
 * 問題排查紀錄（android-logkit）：出問題時匯出一個文字檔給 AI 看。
 * 內容含 APP 版本、手機型號、背景限制、最近的結束原因、偵測紀錄、每日行程與指令模式的紀錄。
 */
@Composable
fun LogCard() {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    var busy by remember { mutableStateOf(false) }
    val status = remember(tick, busy) { HLog.statusText(ctx) }
    var auto by remember { mutableStateOf(HLog.isAutoUpload(ctx)) }
    val upload = remember(tick, busy) { HLog.uploadStatusText(ctx) + "\n上傳到：" + HLog.uploadFolderLabel(ctx) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        background(ctx, { c -> c.contentResolver.openOutputStream(uri)!!.use { HLog.writeReport(c, it) }; "已存檔" }) { busy = false }
    }

    Card {
        Text(
            "記錄排程、鬧鐘、服務啟停、語音播報與錯誤，出問題時匯出給 AI 排查。身分證、手機、Email、API key 會自動遮罩；只存在手機上，約 1 MB 後自動覆蓋舊的。",
            color = C.text, style = MaterialTheme.typography.bodyMedium,
        )
        Text(status, color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlineButton(if (busy) "整理中…" else "傳給 Claude", primary = true, enabled = !busy) {
                busy = true
                HLog.uploadAsync(ctx, HLog.REASON_MANUAL) { name, err ->
                    (ctx as? Activity)?.runOnUiThread {
                        busy = false
                        tick++
                        Toast.makeText(ctx, if (err == null) "已存成 $name，Dropsync 同步後 Claude 就能讀" else "上傳失敗：$err", Toast.LENGTH_LONG).show()
                    }
                }
            }
            OutlineButton("分享 Log", enabled = !busy) {
                busy = true
                background(ctx, { c ->
                    val intent = HLog.shareIntent(c)
                    (ctx as? Activity)?.runOnUiThread { ctx.startActivity(intent) }
                    null
                }) { busy = false }
            }
            OutlineButton("存成檔案", enabled = !busy) { save.launch(HLog.exportName(ctx)) }
            OutlineButton("清除") {
                HLog.clear(ctx)
                tick++
            }
        }
        Text(upload, color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
        ToggleRow(
            "自動傳給 Claude",
            "每天一次，閃退或沒有回應後下次打開也會自動傳。存在跟每日備份同一個資料夾，只留最近 ${HLog.UPLOAD_KEEP} 份。",
            auto,
        ) { auto = it; HLog.setAutoUpload(ctx, it) }
    }
}

/** 在背景執行 work，回主執行緒顯示訊息（work 回傳 null 就不顯示）並呼叫 done */
private fun background(ctx: Context, work: (Context) -> String?, done: () -> Unit) {
    Thread {
        val msg = runCatching { work(ctx.applicationContext) }.fold({ it }, { "匯出失敗：${it.message}" })
        (ctx as? Activity)?.runOnUiThread {
            done()
            if (msg != null) Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
        }
    }.start()
}
