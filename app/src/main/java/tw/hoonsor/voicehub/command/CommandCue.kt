package tw.hoonsor.voicehub.command

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import tw.hoonsor.voicehub.BuildConfig
import tw.hoonsor.voicehub.Graph

/**
 * 指令模式開啟、關閉時的語音提示（F45，倬 2026-12-24）：只在聲音會從藍牙出來時唸，
 * 因為戴耳機時手機多半不在眼前，看不到上方的膠囊；沒接藍牙時不出聲，不會從喇叭突然講話。
 * 用手機內建語音，沒網路也能唸。
 */
object CommandCue {
    const val TEXT_ON = "已開啟指令模式"
    const val TEXT_OFF = "已關閉指令模式"

    /** 對話畫面剛關（或被跳板畫面短暫蓋住）多久內不唸：對話自己已經唸過「已開啟指令模式」 */
    const val ASSISTANT_GRACE_MS = 2_000L

    /** 語音引擎沒回報唸完時最多等多久，避免麥克風一直被靜音 */
    private const val MAX_SPEAK_MS = 6_000L

    /** 關閉時等服務收完再唸：服務結束會取消它自己還在唸的句子，那會連提示一起停掉 */
    private const val OFF_DELAY_MS = 300L

    private var job: Job? = null

    fun isBluetooth(type: Int): Boolean = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_HEARING_AID -> true
        else -> false
    }

    /** [assistantGoneMs]：對話畫面離開多久了；null＝這次開機後沒開過 */
    fun shouldSpeak(enabled: Boolean, outputs: List<Int>, assistantOpen: Boolean, assistantGoneMs: Long?, inCall: Boolean): Boolean =
        enabled && !inCall && !assistantOpen && (assistantGoneMs == null || assistantGoneMs >= ASSISTANT_GRACE_MS) && outputs.any(::isBluetooth)

    /** 媒體聲音現在從哪裡出來；Android 12 以前查不到路由，改看接著哪些裝置 */
    private fun outputs(ctx: Context, am: AudioManager): List<Int> {
        // 模擬器接不了藍牙耳機：除錯版放一個 files/fake_bluetooth 檔案就當作接著
        if (BuildConfig.DEBUG && java.io.File(ctx.filesDir, "fake_bluetooth").exists()) return listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        return runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                am.getAudioDevicesForAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()).map { it.type }
            } else am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
        }.getOrDefault(emptyList())
    }

    private fun wanted(ctx: Context, am: AudioManager): Boolean {
        val gone = CommandMode.assistantClosedAt.takeIf { it > 0 }?.let { SystemClock.elapsedRealtime() - it }
        val inCall = am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION
        return shouldSpeak(Graph.settings.commandCue, outputs(ctx, am), CommandMode.assistantOpen, gone, inCall)
    }

    /** 開啟時呼叫（主執行緒）。[mute]：true＝開始唸，麥克風先不要聽；false＝唸完了 */
    fun opened(ctx: Context, mute: (Boolean) -> Unit) {
        val app = ctx.applicationContext
        val am = app.getSystemService(AudioManager::class.java)
        job?.cancel()
        if (!wanted(app, am)) return
        mute(true)
        job = Graph.appScope.launch {
            try { say(am, TEXT_ON) } finally { mute(false) }
        }
    }

    /** 關閉時呼叫（主執行緒）：手動、語音、通知、快速設定磚、自動關閉都會到這裡 */
    fun closed(ctx: Context) {
        val app = ctx.applicationContext
        val am = app.getSystemService(AudioManager::class.java)
        job?.cancel()
        if (!wanted(app, am)) return
        job = Graph.appScope.launch {
            delay(OFF_DELAY_MS)
            if (!CommandMode.on.value) say(am, TEXT_OFF)
        }
    }

    /** 唸一句；正在放音樂時先把音樂壓低，唸完還原 */
    private suspend fun say(am: AudioManager, text: String) {
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .build()
        runCatching { am.requestAudioFocus(focus) }
        try {
            val done = withTimeoutOrNull(MAX_SPEAK_MS) { Graph.speaker.speak(text, Graph.settings.speechRate, allowCloud = false); true }
            CommandMode.log(if (done == true) "藍牙語音提示「$text」" else "藍牙語音提示逾時「$text」")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CommandMode.log("藍牙語音提示失敗：${e.javaClass.simpleName}")
        } finally {
            runCatching { am.abandonAudioFocusRequest(focus) }
        }
    }
}
