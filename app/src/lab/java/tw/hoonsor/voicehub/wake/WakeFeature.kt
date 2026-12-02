package tw.hoonsor.voicehub.wake

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import tw.hoonsor.voicehub.Graph
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * LAB 版的喚醒詞開關。真正聽聲音的是 [WakeService]（前台服務，type=microphone）。
 *
 * Android 14 起，麥克風類的前台服務只能在 APP 畫面開著時啟動，所以 [sync] 由設定頁、主畫面
 * onResume 呼叫；開機後要等倬打開一次語音總控才會恢復（[WakeBootReceiver] 會發通知提醒）。
 */
object WakeFeature {
    const val available = true

    private val logFlow = MutableStateFlow<List<String>>(emptyList())
    /** 偵測紀錄（最新在前，最多 30 筆），設定頁顯示，用來看誤觸多不多 */
    val log: StateFlow<List<String>> = logFlow.asStateFlow()

    private val statusFlow = MutableStateFlow("未啟動")
    /** 一行狀態：聆聽中、暫停（沒充電／對話中）、錯誤原因 */
    val status: StateFlow<String> = statusFlow.asStateFlow()

    private val diagFlow = MutableStateFlow("")
    /** 診斷（設定頁開著時才算）：麥克風音量、差一點觸發的次數 */
    val diag: StateFlow<String> = diagFlow.asStateFlow()

    /** 設定頁的喚醒詞卡片看得到時為 true：聆聽迴圈多跑一個寬鬆門檻的偵測、回報音量 */
    @Volatile var diagnose = false

    internal fun setDiag(s: String) { diagFlow.value = s }

    @Volatile internal var assistantOpen = false

    internal fun setStatus(s: String) { statusFlow.value = s }

    internal fun log(msg: String) {
        val time = SimpleDateFormat("MM/dd HH:mm:ss", Locale.TAIWAN).format(Date())
        logFlow.value = (listOf("$time  $msg") + logFlow.value).take(30)
    }

    /** 依設定開或關服務。從背景呼叫被系統拒絕時不當掉，只記錄原因 */
    fun sync(ctx: Context) {
        val intent = Intent(ctx, WakeService::class.java)
        if (Graph.settings.wakeEnabled) {
            runCatching { ctx.startForegroundService(intent) }
                .onFailure { setStatus("無法啟動（${it.javaClass.simpleName}），打開語音總控一次即可") }
        } else {
            ctx.stopService(intent)
            setStatus("未啟動")
        }
    }

    /** 指令模式開關時呼叫：指令模式開著就讓出麥克風（指令模式自己會聽「嘿賈維斯」） */
    fun refresh() {
        WakeService.instance?.refresh()
    }

    /** 對話畫面打開：它要用麥克風，喚醒詞先停 */
    fun assistantOpened() {
        assistantOpen = true
        WakeService.instance?.refresh()
    }

    /** 對話畫面關掉：恢復聆聽 */
    fun assistantClosed(ctx: Context) {
        assistantOpen = false
        WakeService.instance?.refresh()
    }
}
