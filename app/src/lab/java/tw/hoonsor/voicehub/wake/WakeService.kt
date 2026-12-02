package tw.hoonsor.voicehub.wake

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import tw.hoonsor.voicehub.Graph
import tw.hoonsor.voicehub.R
import tw.hoonsor.voicehub.assistant.AssistantLauncher
import tw.hoonsor.voicehub.ui.MainActivity

/**
 * 喚醒詞聆聽（LAB 版）：前台服務讀麥克風 16 kHz 單聲道，餵給 sherpa-onnx 關鍵字偵測，
 * 聽到喚醒詞就叫出對話畫面。聲音只在記憶體裡處理，不存檔、不連網。
 *
 * 麥克風只在 [WakeRules.shouldListen] 成立時開著：對話畫面開著、通話中、
 * 選了「只在充電時」而沒在充電時都會關掉麥克風（服務本身留著，狀態列通知會寫原因）。
 */
class WakeService : Service() {
    private var spotter: KeywordSpotter? = null
    private var loadedThreshold = -1f
    @Volatile private var worker: Thread? = null
    @Volatile private var running = false
    private var lastWakeAt = 0L

    private val power = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refresh()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(AudioManager.ACTION_HEADSET_PLUG)
        }
        // 系統廣播，不需要對其他 APP 開放
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(power, filter, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(power, filter)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Graph.settings.wakeEnabled = false
            stopSelf()
            return START_NOT_STICKY
        }
        channel()
        startForeground(ONGOING_ID, ongoing("準備中…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        refresh()
        return START_STICKY
    }

    override fun onDestroy() {
        instance = null
        runCatching { unregisterReceiver(power) }
        stopListening()
        spotter?.release()
        spotter = null
        WakeFeature.setStatus("未啟動")
        super.onDestroy()
    }

    /** 設定、充電狀態、對話畫面開關改變時呼叫：決定麥克風要不要開 */
    fun refresh() {
        val s = Graph.settings
        val audio = getSystemService(AudioManager::class.java)
        val inCall = audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION
        val command = tw.hoonsor.voicehub.command.CommandMode.on.value
        val listen = !command && WakeRules.shouldListen(s.wakeEnabled, s.wakeChargingOnly, charging(), WakeFeature.assistantOpen, inCall)
        if (listen) startListening() else {
            stopListening()
            val why = when {
                !s.wakeEnabled -> "已關閉"
                command -> "指令模式開著，由指令模式聽喚醒詞"
                WakeFeature.assistantOpen -> "對話中，暫停聆聽"
                inCall -> "通話中，暫停聆聽"
                else -> "沒在充電，暫停聆聽（選了「只在充電時」）"
            }
            show(why)
        }
    }

    private fun charging(): Boolean {
        val bm = getSystemService(BatteryManager::class.java)
        return bm.isCharging || registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)?.let { it != 0 } == true
    }

    private fun show(text: String) {
        WakeFeature.setStatus(text)
        getSystemService(NotificationManager::class.java).notify(ONGOING_ID, ongoing(text))
    }

    @SuppressLint("MissingPermission")
    private fun startListening() {
        if (running) return
        // 上一輪的聆聽執行緒（例如剛叫出畫面時自己停下來的）要先結束，才能重用引擎
        worker?.let { t -> runCatching { t.join(1_000) } }
        worker = null
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            show("沒有麥克風權限")
            return
        }
        val preset = WakePreset.of(Graph.settings.wakePreset)
        val threshold = WakeSensitivity.of(Graph.settings.wakeSensitivity).threshold
        val kws = try {
            loadSpotter(threshold)
        } catch (e: Throwable) {
            Log.w(TAG, "載入喚醒詞模型失敗", e)
            show("載入模型失敗：${e.javaClass.simpleName}")
            return
        }
        running = true
        show("聆聽中：說「${preset.label}」")
        worker = Thread({ loop(kws, preset) }, "wake-word").also { it.start() }
    }

    private fun stopListening() {
        running = false
        worker?.let { t -> runCatching { t.join(1_000) } }
        worker = null
    }

    /** 門檻改了要重建引擎（門檻是建立時的設定） */
    private fun loadSpotter(threshold: Float): KeywordSpotter {
        spotter?.let { if (loadedThreshold == threshold) return it; it.release() }
        return KeywordSpotter(assets, spotterConfig(threshold)).also { spotter = it; loadedThreshold = threshold }
    }

    private fun spotterConfig(threshold: Float): KeywordSpotterConfig {
        val dir = "kws"
        return KeywordSpotterConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = "$dir/encoder.onnx",
                    decoder = "$dir/decoder.onnx",
                    joiner = "$dir/joiner.onnx",
                ),
                tokens = "$dir/tokens.txt",
                modelType = "zipformer2",
                numThreads = 1,
            ),
            keywordsFile = "$dir/keywords.txt",
            keywordsThreshold = threshold,
        )
    }

    @SuppressLint("MissingPermission")
    private fun loop(kws: KeywordSpotter, preset: WakePreset) {
        val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, SAMPLE_RATE))
        } catch (e: Exception) {
            running = false
            show("無法開啟麥克風：${e.javaClass.simpleName}")
            return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            running = false
            show("無法開啟麥克風（可能被其他 APP 占用）")
            return
        }
        val stream: OnlineStream = kws.createStream(WakeRules.keywordLine(preset))
        val buf = ShortArray(SAMPLE_RATE / 10) // 0.1 秒
        val samples = FloatArray(buf.size)
        // 診斷（設定頁開著時）：多一個寬鬆門檻的偵測，算「差一點」；每秒回報一次音量
        var loose: KeywordSpotter? = null
        var looseStream: OnlineStream? = null
        var pendingLooseAt = 0L
        var peakDb = -90.0
        var chunks = 0
        try {
            rec.startRecording()
            while (running) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) continue
                for (i in 0 until n) samples[i] = buf[i] / 32768f
                val chunk = if (n == buf.size) samples else samples.copyOf(n)
                stream.acceptWaveform(chunk, SAMPLE_RATE)
                var woke = false
                while (kws.isReady(stream)) {
                    kws.decode(stream)
                    if (kws.getResult(stream).keyword.isNotBlank()) {
                        kws.reset(stream)
                        woke = true
                    }
                }
                if (WakeFeature.diagnose) {
                    if (loose == null) runCatching {
                        loose = KeywordSpotter(assets, spotterConfig(WakeRules.LOOSE_THRESHOLD))
                        looseStream = loose!!.createStream(WakeRules.keywordLine(preset))
                    }
                    val ls = looseStream
                    val lk = loose
                    if (lk != null && ls != null) {
                        ls.acceptWaveform(chunk, SAMPLE_RATE)
                        while (lk.isReady(ls)) {
                            lk.decode(ls)
                            if (lk.getResult(ls).keyword.isNotBlank()) {
                                lk.reset(ls)
                                if (pendingLooseAt == 0L) pendingLooseAt = SystemClock.elapsedRealtime()
                            }
                        }
                    }
                    peakDb = maxOf(peakDb, WakeRules.levelDb(samples, n))
                    if (++chunks % 10 == 0) {
                        WakeFeature.setDiag("麥克風音量（最近 1 秒最大）：${peakDb.toInt()} dB，${WakeRules.levelWord(peakDb)}")
                        peakDb = -90.0
                    }
                }
                if (woke) {
                    pendingLooseAt = 0L
                    onWake(preset)
                } else if (pendingLooseAt != 0L && SystemClock.elapsedRealtime() - pendingLooseAt > WakeRules.NEAR_MISS_WINDOW_MS) {
                    pendingLooseAt = 0L
                    WakeFeature.log("差一點：聽到很像「${preset.label}」的聲音，但目前的靈敏度不會叫出")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "聆聽中斷", e)
            show("聆聽中斷：${e.javaClass.simpleName}")
        } finally {
            runCatching { rec.stop() }
            rec.release()
            stream.release()
            looseStream?.release()
            loose?.release()
            WakeFeature.setDiag("")
        }
    }

    private fun onWake(preset: WakePreset) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastWakeAt < WakeRules.COOLDOWN_MS) return
        lastWakeAt = now
        if (!tw.hoonsor.voicehub.assistant.LockLaunch.allowed(this)) {
            WakeFeature.log("聽到「${preset.label}」，但螢幕鎖定中，不叫出（設定可改）")
            return
        }
        // 先讓出麥克風再開對話畫面（畫面 onResume 也會再呼叫一次 assistantOpened）
        WakeFeature.assistantOpen = true
        running = false
        android.os.Handler(mainLooper).post {
            val how = AssistantLauncher.launch(this) { WakeFeature.log(it) }
            WakeFeature.log("聽到「${preset.label}」，叫出語音總控（$how）")
            // 畫面沒出現（被擋、改發通知）時，幾秒後恢復聆聽
            android.os.Handler(mainLooper).postDelayed({
                if (tw.hoonsor.voicehub.assistant.AssistantActivity.lastResumedAt < now) {
                    WakeFeature.assistantOpen = false
                    refresh()
                }
            }, 5_000)
        }
    }

    private fun channel() {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "喚醒詞聆聽", NotificationManager.IMPORTANCE_LOW))
    }

    private fun ongoing(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, WakeService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle("喚醒詞")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "關閉喚醒詞", stop).build())
            .build()
    }

    companion object {
        private const val TAG = "WakeService"
        private const val SAMPLE_RATE = 16_000
        private const val CHANNEL = "wake"
        private const val ONGOING_ID = 7301
        private const val ACTION_STOP = "tw.hoonsor.voicehub.wake.STOP"
        @Volatile var instance: WakeService? = null
    }
}

/** 開機後麥克風服務不能自己啟動（Android 14 起），發通知請倬點一下 */
class WakeBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!Graph.settings.wakeEnabled) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("wake_boot", "喚醒詞恢復提醒", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(
            7302,
            Notification.Builder(context, "wake_boot")
                .setSmallIcon(R.drawable.ic_tile)
                .setContentTitle("點這裡恢復喚醒詞")
                .setContentText("手機重新開機後，要打開語音總控一次才會開始聽喚醒詞")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }
}
