package tw.hoonsor.voicehub.assistant

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.PowerManager

/**
 * 螢幕關著時接音量鍵（v0.34.0）。
 *
 * 螢幕關著、沒有在播聲音時，系統把音量鍵整個丟掉：無障礙服務收不到、音量也不會變（倬 2026-12-12 實機 Log：
 * 關螢幕按完全沒有紀錄；模擬器 API 37 也一樣，連媒體工作階段都收不到）。有聲音在播時，系統才會拿音量鍵調媒體音量，
 * 所以螢幕一關就播一段無聲音訊，音量變化廣播再由 [VolumeGestureCore] 偵測（跟聽音樂時同一條路），按完照常還原音量。
 *
 * - 代價：播放期間手機不會深度休眠，比較耗電。所以只在螢幕關掉後的一段時間內有效（設定 volumeScreenOffMinutes，預設 10 分鐘）。
 * - 別的 APP 同時在播也沒關係：不要音訊焦點、聲音是靜音，音量鍵照樣調媒體音量、照樣偵測得到。
 * - 螢幕一亮就停，亮著時照舊由無障礙服務或音量廣播偵測。
 * - 用 USAGE_ASSISTANT 播（一樣走媒體音量），電池統計裡看得出是語音總控的助理音訊。
 */
class ScreenOffVolumeKeys(private val ctx: Context) {
    private val audio = ctx.getSystemService(AudioManager::class.java)
    private val power = ctx.getSystemService(PowerManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var track: AudioTrack? = null
    private var screenOff = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> { screenOff = true; update("螢幕關閉") }
                Intent.ACTION_SCREEN_ON -> { screenOff = false; update("螢幕亮起") }
            }
        }
    }

    fun start() {
        val f = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON) }
        ctx.registerReceiver(screenReceiver, f)
        screenOff = !power.isInteractive
        update("啟動")
    }

    fun stop() {
        main.removeCallbacks(expire)
        runCatching { ctx.unregisterReceiver(screenReceiver) }
        release()
    }

    private val expire = Runnable { expired = true; update("螢幕關掉超過設定時間") }
    private var expired = false

    private fun update(why: String) {
        val minutes = tw.hoonsor.voicehub.Graph.settings.volumeScreenOffMinutes
        if (!screenOff) {
            expired = false
            main.removeCallbacks(expire)
        } else if (why == "螢幕關閉" || why == "啟動") {
            expired = false
            main.removeCallbacks(expire)
            if (minutes > 0) main.postDelayed(expire, minutes * 60_000L)
        }
        val want = screenOff && minutes != 0 && !expired
        if (want && track == null) open(why)
        else if (!want && track != null) {
            release()
            VolumeGestureService.log("[熄屏] 交還音量鍵（$why）")
        }
    }

    private fun open(why: String) {
        // 系統只在「有聲音在播」時把熄屏的音量鍵拿去調媒體音量（媒體工作階段只標播放中也不夠，模擬器 API 37 實測整個被丟掉），
        // 所以播一段無聲的音訊。音量變化廣播再由 VolumeGestureCore 偵測（跟聽音樂時同一條路），按完會照常還原音量。
        val rate = 8000
        val frames = rate / 2
        val t = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(frames * 2)
                .build().apply {
                    write(ShortArray(frames), 0, frames)
                    setLoopPoints(0, frames, -1)
                    play()
                }
        }.getOrElse {
            VolumeGestureService.log("[熄屏] 開不了無聲音訊：${it.javaClass.simpleName}")
            return
        }
        track = t
        VolumeGestureService.log("[熄屏] 接手音量鍵（$why）")
    }

    private fun release() {
        track?.let { t -> runCatching { t.stop(); t.release() } }
        track = null
    }
}
