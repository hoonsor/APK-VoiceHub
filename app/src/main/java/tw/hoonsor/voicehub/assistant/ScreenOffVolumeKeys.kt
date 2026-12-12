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
 * 備案（v0.35.1 起預設關閉）：模擬器 API 37 螢幕關著、沒在播聲音時把音量鍵整個丟掉；有聲音在播時系統才拿音量鍵調媒體音量，
 * 所以螢幕一關就播一段無聲音訊，音量變化廣播再由 [VolumeGestureCore] 偵測。
 * 倬的 OPPO 實機上熄屏時加減加、加加減減照樣有效（2026-12-12），所以實機不一定需要；等診斷紀錄（[stateTag]）證實再決定。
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
                Intent.ACTION_SCREEN_OFF -> { screenOff = true; VolumeGestureService.log("[螢幕] 關閉"); update("螢幕關閉") }
                Intent.ACTION_SCREEN_ON -> { screenOff = false; VolumeGestureService.log("[螢幕] 亮起"); update("螢幕亮起") }
                Intent.ACTION_USER_PRESENT -> VolumeGestureService.log("[螢幕] 解鎖")
            }
        }
    }

    fun start() {
        val f = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT) }
        ctx.registerReceiver(screenReceiver, f)
        appCtx = ctx.applicationContext
        screenOff = !power.isInteractive
        logSystemKeySettings(ctx)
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
        silentPlaying = true
        VolumeGestureService.log("[熄屏] 接手音量鍵（$why）")
    }

    private fun release() {
        track?.let { t -> runCatching { t.stop(); t.release() } }
        track = null
        silentPlaying = false
    }

    companion object {
        @Volatile private var appCtx: Context? = null
        @Volatile var silentPlaying = false
            private set

        /**
         * 診斷用（v0.35.1，倬 2026-12-12：熄屏時加減加、加加減減有效，減減減開不了指令模式）：
         * 每筆偵測紀錄後面加上當下的螢幕狀態，分得出「螢幕關著」與「亮著停在鎖定畫面」。
         */
        fun stateTag(): String {
            val c = appCtx ?: return ""
            val on = c.getSystemService(PowerManager::class.java).isInteractive
            val locked = c.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
            val parts = listOf(if (on) "螢幕亮" else "螢幕關") + (if (locked) listOf("鎖定") else emptyList()) +
                (if (silentPlaying) listOf("無聲音訊中") else emptyList())
            return "〔${parts.joinToString("·")}〕"
        }

        /**
         * 只寫進 APP Log：列出系統設定裡跟音量鍵、熄屏手勢、快速相機有關的項目（不同廠牌名稱不同，所以用關鍵字掃），
         * 用來查 ColorOS 是不是在螢幕關著時先把音量下鍵拿去做別的事。只讀名稱與數值，不含個資。
         */
        private fun logSystemKeySettings(ctx: Context) {
            val key = Regex("volume|vol_key|snapshot|quick_?camera|camera_?double|double_?(click|tap|press)|screen_?off|gesture|flashlight|torch|blackscreen|black_screen", RegexOption.IGNORE_CASE)
            // 各音量串流的大小（volume_music_speaker 之類）跟按鍵行為無關，略過免得太長
            val streamLevel = Regex("^volume_(music|alarm|voice|ring|notification|bluetooth|system|tts|accessibility|assistant|dtmf|call)", RegexOption.IGNORE_CASE)
            for ((name, uri) in listOf("system" to android.provider.Settings.System.CONTENT_URI, "secure" to android.provider.Settings.Secure.CONTENT_URI, "global" to android.provider.Settings.Global.CONTENT_URI)) {
                val found = runCatching {
                    ctx.contentResolver.query(uri, arrayOf("name", "value"), null, null, null)?.use { c ->
                        buildList { while (c.moveToNext()) { val n = c.getString(0) ?: continue; if (key.containsMatchIn(n) && !streamLevel.containsMatchIn(n)) add("$n=${c.getString(1)?.take(40)}") } }
                    }
                }.getOrNull()
                tw.hoonsor.log.HLog.i("診斷", "系統設定（$name）音量鍵相關：${found?.joinToString("、") ?: "讀不到"}")
            }
        }
    }
}
