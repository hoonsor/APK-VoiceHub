package tw.hoonsor.voicehub.indicator

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import tw.hoonsor.voicehub.assistant.VolumeGestureService
import tw.hoonsor.voicehub.indicator.RecordingIndicatorLogic as L

/**
 * 接收「錄音指示」有序廣播（契約：docs/AGENT_PROTOCOL.md 附錄「錄音指示廣播」）。
 * manifest 以 signature 權限 tw.hoonsor.permission.AGENT 保護，只有同簽章的 Hoonsor APP 送得進來。
 *
 * 回覆碼必須在 onReceive 回傳前決定：
 * - manifest 宣告的接收器本來就在主執行緒執行 → 直接做完視窗操作，用實際結果回覆（加視窗失敗會當下回 0）。
 * - 萬一不在主執行緒 → 用 Handler 切到主執行緒，回覆碼依「無障礙服務在不在、這個來源是否剛失敗過」先決定；
 *   加視窗失敗的話，下一次 heartbeat 回 0。
 */
class RecordingIndicatorReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != L.ACTION) return
        val state = L.parseState(intent.getStringExtra(L.EXTRA_STATE))
        val source = intent.getStringExtra(L.EXTRA_SOURCE)?.trim().orEmpty()
        val code = when {
            state == L.State.STOP && source.isEmpty() -> L.RESULT_DRAWN
            state == null || source.isEmpty() -> {
                VolumeGestureService.log("錄音膠囊：收到格式不對的廣播（state=${intent.getStringExtra(L.EXTRA_STATE)}、有沒有 source=${source.isNotEmpty()}），不處理")
                L.RESULT_CANNOT
            }
            else -> {
                val entry = parse(intent, source)
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    RecordingIndicator.handle(state, entry)
                } else {
                    val predicted = RecordingIndicator.predictResult(state, source)
                    Handler(Looper.getMainLooper()).post { RecordingIndicator.handle(state, entry) }
                    predicted
                }
            }
        }
        if (isOrderedBroadcast) resultCode = code
    }

    private fun parse(intent: Intent, source: String): L.Entry {
        val extras = intent.extras
        // 對方可能用 Int 或 Long 放數字，兩種都收
        @Suppress("DEPRECATION")
        fun num(key: String): Number? = extras?.get(key) as? Number
        return L.Entry(
            source = source,
            label = intent.getStringExtra(L.EXTRA_LABEL).orEmpty(),
            startedAt = num(L.EXTRA_STARTED_AT)?.toLong() ?: 0L,
            offsetDp = num(L.EXTRA_OFFSET_DP)?.toInt() ?: -1,
            paused = extras?.getBoolean(L.EXTRA_PAUSED, false) ?: false,
            elapsedMs = num(L.EXTRA_ELAPSED_MS)?.toLong(),
            receivedWall = System.currentTimeMillis(),
            receivedMono = SystemClock.elapsedRealtime(),
        )
    }
}
