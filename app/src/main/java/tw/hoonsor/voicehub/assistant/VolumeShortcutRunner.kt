package tw.hoonsor.voicehub.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CancellationException
import tw.hoonsor.voicehub.Graph
import tw.hoonsor.voicehub.R
import tw.hoonsor.voicehub.agent.AgentApi
import tw.hoonsor.voicehub.agent.AgentResult
import tw.hoonsor.voicehub.voice.VolumeBinding

/**
 * 執行音量鍵快捷動作（設定 › 音量鍵快捷動作）：不叫出對話畫面、不唸。
 * - 成功：只記偵測紀錄（目標 APP 自己會給回饋，例如靈感筆記會震動）
 * - NEEDS_UI：用 errorData.intentUri 開畫面（有無障礙服務時用它開，從背景才不會被擋；開不了發可點的通知）
 * - 失敗（含要確認的動作：快捷動作不支援確認）：發通知寫出原因
 * 偵測紀錄與 HLog 只寫按法、APP 與動作名稱、結果，不寫回傳內容。
 */
object VolumeShortcutRunner {
    private const val CHANNEL = "volume_shortcut"
    private const val FAIL_ID = 43
    private const val OPEN_ID = 44

    /** 執行一次；trigger 是紀錄的開頭（例如「[無障礙] 按法加加減減」或「[測試]」）。回傳一句結果（設定頁顯示） */
    suspend fun run(ctx: Context, b: VolumeBinding, trigger: String, locked: Boolean = false): String {
        val reg = Graph.registry
        // 目錄還沒抓到這個 APP（剛開機、APP 剛裝好）：先重抓一次
        if (reg.resolve(b.target, b.action) == null) {
            try { reg.refresh() } catch (e: CancellationException) { throw e } catch (e: Exception) { tw.hoonsor.log.HLog.w("快捷", "重抓動作目錄失敗：${e.javaClass.simpleName}") }
        }
        val r = try {
            reg.execute(b.target, b.action, org.json.JSONObject(b.params.toString()), confirmToken = null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AgentResult.fail(AgentApi.INTERNAL, e.message ?: e.javaClass.simpleName)
        }
        val head = "$trigger：執行 ${b.displayName}${if (locked) "（鎖定中，快捷動作照樣執行）" else ""}"
        val outcome = when {
            r.ok -> "成功"
            r.errorCode == AgentApi.NEEDS_UI -> openUi(ctx, b, r)
            r.errorCode == AgentApi.NEEDS_CONFIRMATION -> {
                val why = "這個動作要確認，音量鍵快捷動作不能確認，請改在對話中說"
                notifyFail(ctx, b, why)
                "失敗：$why"
            }
            else -> {
                val why = r.errorMessage?.ifBlank { null } ?: r.errorCode ?: "沒有說明原因"
                notifyFail(ctx, b, why)
                "失敗：$why"
            }
        }
        VolumeGestureService.log("$head → $outcome")
        return outcome
    }

    /** 開目標 APP 要的畫面；回傳紀錄用的一句話 */
    private fun openUi(ctx: Context, b: VolumeBinding, r: AgentResult): String {
        val uri = r.errorData?.optString("intentUri")?.takeIf { it.isNotBlank() }
        if (uri == null) {
            val why = "${b.appLabel.ifBlank { "APP" }}要開畫面，但沒有給畫面位置"
            notifyFail(ctx, b, why)
            return "失敗：$why"
        }
        val intent = runCatching { Intent.parseUri(uri, Intent.URI_INTENT_SCHEME) }.getOrElse {
            val why = "畫面位置格式不對"
            notifyFail(ctx, b, why)
            return "失敗：$why"
        }
        // 設定頁按「測試」時 APP 在前景，直接開就好
        if (ctx is android.app.Activity && runCatching { ctx.startActivity(Intent(intent)) }.isSuccess) return "開畫面"
        val via = AssistantLauncher.startFromBackground(ctx, Intent(intent), VolumeGestureService::log)
        if (via != null) return "開畫面（$via）"
        notifyOpen(ctx, b, intent)
        return "開畫面：不能從背景直接開，改發通知"
    }

    private fun channel(ctx: Context): NotificationManager {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "音量鍵快捷動作", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "音量鍵快捷動作失敗、或要你點一下才能開畫面時通知"
        })
        return nm
    }

    private fun notifyFail(ctx: Context, b: VolumeBinding, why: String) {
        val open = PendingIntent.getActivity(
            ctx, FAIL_ID, Intent(ctx, tw.hoonsor.voicehub.ui.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        runCatching {
            channel(ctx).notify(
                FAIL_ID,
                Notification.Builder(ctx, CHANNEL)
                    .setSmallIcon(R.drawable.ic_tile)
                    .setContentTitle("${b.displayName} 沒有成功")
                    .setContentText(why)
                    .setStyle(Notification.BigTextStyle().bigText(why))
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build(),
            )
        }
    }

    private fun notifyOpen(ctx: Context, b: VolumeBinding, intent: Intent) {
        val pi = PendingIntent.getActivity(
            ctx, OPEN_ID, Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = "系統不讓語音總控從背景直接打開畫面，點這裡開啟。開啟「設定 › 音量鍵叫出」的無障礙服務後就能直接開。"
        runCatching {
            channel(ctx).notify(
                OPEN_ID,
                Notification.Builder(ctx, CHANNEL)
                    .setSmallIcon(R.drawable.ic_tile)
                    .setContentTitle("點這裡執行 ${b.displayName}")
                    .setContentText(text)
                    .setStyle(Notification.BigTextStyle().bigText(text))
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setTimeoutAfter(60_000)
                    .build(),
            )
        }
    }
}
