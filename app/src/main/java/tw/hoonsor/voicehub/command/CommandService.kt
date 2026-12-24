package tw.hoonsor.voicehub.command

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.service.quicksettings.TileService
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import tw.hoonsor.voicehub.Graph
import tw.hoonsor.voicehub.R
import tw.hoonsor.voicehub.agent.Orchestrator.CommandOutcome
import tw.hoonsor.voicehub.agent.SttFixes
import tw.hoonsor.voicehub.ai.LlmClient
import tw.hoonsor.voicehub.assistant.AssistantLauncher
import tw.hoonsor.voicehub.assistant.AssistantViewModel
import tw.hoonsor.voicehub.ui.MainActivity
import tw.hoonsor.voicehub.voice.Vad
import tw.hoonsor.voicehub.voice.Wav

/**
 * 指令模式的前台服務（麥克風）：一條執行緒一直讀麥克風、用 [Vad] 切出一句一句，
 * 另一條協程把每句轉文字（先線上後離線，或只用離線）交給 [tw.hoonsor.voicehub.agent.Orchestrator.command]。
 * 聲音只在記憶體裡，不存檔。對話畫面開著、通話中會讓出麥克風（服務留著，圓點變灰）。
 */
class CommandService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val main = Handler(Looper.getMainLooper())
    private var bubble: CommandIndicator? = null
    @Volatile private var worker: Thread? = null
    @Volatile private var running = false
    /** 一次處理一句；處理中又講話就丟掉（避免排隊越積越多，執行時機也不對了） */
    private val segments = Channel<ShortArray>(capacity = 1, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_LATEST)

    private val audioMode = AudioManager.OnModeChangedListener { main.post { refresh() } }

    /** 自動關閉期限（elapsedRealtime 毫秒），見 [CommandAutoOff] */
    private var autoOffAt = 0L
    private var paused = false
    private val autoOffCheck = Runnable { checkAutoOff() }

    private fun idleMs() = CommandAutoOff.minutesToMs(Graph.settings.commandIdleMinutes)
    private fun extendMs() = CommandAutoOff.minutesToMs(Graph.settings.commandExtendMinutes)

    private fun scheduleAutoOff(at: Long) {
        autoOffAt = at
        main.removeCallbacks(autoOffCheck)
        if (at == CommandAutoOff.NEVER) return
        main.postDelayed(autoOffCheck, (at - SystemClock.elapsedRealtime()).coerceAtLeast(0) + 50)
    }

    private fun checkAutoOff() {
        val now = SystemClock.elapsedRealtime()
        if (autoOffAt == CommandAutoOff.NEVER) return
        if (now < autoOffAt) { scheduleAutoOff(autoOffAt); return }
        if (paused) return // 暫停中不關；恢復收音時 refresh() 會重新排期限
        CommandMode.log("自動關閉（${Graph.settings.commandIdleMinutes} 分鐘／延長 ${Graph.settings.commandExtendMinutes} 分鐘內沒有指令）")
        CommandMode.stop(this)
    }

    /** 設定頁改了自動關閉時間：從現在重新計時 */
    fun autoOffSettingsChanged() {
        scheduleAutoOff(CommandAutoOff.onSettingsChanged(SystemClock.elapsedRealtime(), idleMs()))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        runCatching { getSystemService(AudioManager::class.java).addOnModeChangedListener(mainExecutor, audioMode) }
        scope.launch { for (pcm in segments) handle(pcm) }
        if (tw.hoonsor.voicehub.BuildConfig.DEBUG) scope.launch { debugFeed() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            CommandMode.stop(this)
            return START_NOT_STICKY
        }
        channel()
        startForeground(ONGOING_ID, ongoing("聆聽中"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        Graph.settings.commandOn = true
        val wasOn = CommandMode.on.value
        CommandMode.setOn(true)
        // 要在開始收音（refresh）之前：先讓麥克風不聽，免得把提示語當成指令
        if (!wasOn) CommandCue.opened(this) { muteUntil = if (it) Long.MAX_VALUE else SystemClock.elapsedRealtime() + 500 }
        if (bubble == null) bubble = newIndicator()
        bubble?.show()
        tw.hoonsor.voicehub.wake.WakeFeature.refresh() // 喚醒詞讓出麥克風，改由指令模式聽「嘿賈維斯」
        scheduleAutoOff(CommandAutoOff.onStart(autoOffAt, SystemClock.elapsedRealtime(), idleMs()))
        refresh()
        CommandMode.log("開啟（${CommandEngine.of(Graph.settings.commandEngine).label}）")
        tile()
        // 系統把服務收掉後不自動重開：麥克風服務不能從背景重新啟動
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        tw.hoonsor.log.HLog.i("Service", "指令模式服務停止")
        instance = null
        running = false
        main.removeCallbacks(autoOffCheck)
        runCatching { getSystemService(AudioManager::class.java).removeOnModeChangedListener(audioMode) }
        bubble?.hide()
        bubble = null
        scope.cancel()
        segments.close()
        CommandMode.setOn(false)
        tw.hoonsor.voicehub.wake.WakeFeature.refresh()
        tile()
        super.onDestroy()
    }

    /** v0.34.0 起用上方膠囊（包住鏡頭孔）；倬 2026-12-12 決定取代浮動小圓點 */
    private fun newIndicator(): CommandIndicator = CommandCapsule(this) { CommandMode.stop(this) }

    /** 無障礙服務連上或關掉時重建膠囊：有它才蓋得住狀態列與鎖定畫面，關掉時系統會把那個視窗拿掉 */
    fun rebuildIndicator() {
        val old = bubble ?: return
        old.hide()
        bubble = newIndicator().also { it.show() }
        refresh()
    }

    /** 設定頁預覽用：目前顯示中的膠囊 */
    val capsule: CommandCapsule? get() = bubble as? CommandCapsule

    /** 設定頁微調位置後重新排版 */
    fun relayoutIndicator() {
        (bubble as? CommandCapsule)?.relayout()
    }

    /** 關閉指令模式：停收音、收圓點、停服務 */
    fun stopMode() {
        CommandMode.log("關閉")
        running = false
        CommandCue.closed(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** 設定、對話畫面、通話狀態改變時呼叫：決定麥克風要不要開 */
    fun refresh() {
        val inCall = getSystemService(AudioManager::class.java).mode.let { it == AudioManager.MODE_IN_CALL || it == AudioManager.MODE_IN_COMMUNICATION }
        val listen = CommandRules.shouldListen(Graph.settings.commandOn, CommandMode.assistantOpen, inCall)
        val wasPaused = paused
        paused = !listen
        if (listen && wasPaused) scheduleAutoOff(CommandAutoOff.onStart(autoOffAt, SystemClock.elapsedRealtime(), idleMs()))
        if (listen) {
            startListening()
            bubble?.setPausedReason(null)
            bubble?.setState(BubbleState.LISTENING)
            show("聆聽中")
        } else {
            stopListening()
            val why = if (CommandMode.assistantOpen) "對話中，暫停" else if (inCall) "通話中，暫停" else "已關閉"
            bubble?.setPausedReason(why)
            bubble?.setState(BubbleState.PAUSED)
            show(why)
        }
    }

    private fun show(text: String) {
        CommandMode.setStatus(text)
        getSystemService(NotificationManager::class.java).notify(ONGOING_ID, ongoing(text))
    }

    private fun tile() = runCatching { TileService.requestListeningState(this, ComponentName(this, CommandTileService::class.java)) }

    private fun startListening() {
        if (running) return
        worker?.let { runCatching { it.join(1_000) } }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            show("沒有麥克風權限")
            return
        }
        running = true
        worker = Thread({ loop() }, "command-mic").also { it.start() }
    }

    private fun stopListening() {
        running = false
        worker?.let { runCatching { it.join(1_000) } }
        worker = null
    }

    /** 一直讀麥克風，用 VAD 切句；每 3 個 frame 回報一次音量給圓點 */
    @SuppressLint("MissingPermission")
    private fun loop() {
        val frame = SAMPLE_RATE * 30 / 1000
        val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, frame * 8))
        } catch (e: Exception) {
            running = false
            main.post { show("無法開啟麥克風：${e.javaClass.simpleName}") }
            return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            running = false
            main.post { show("無法開啟麥克風（可能被其他 APP 占用）") }
            return
        }
        val buf = ShortArray(frame)
        var vad = newVad()
        val speech = ShortArrayBuilder()
        val preRoll = ArrayDeque<ShortArray>()
        var tick = 0
        var hearing = false
        try {
            rec.startRecording()
            while (running) {
                val n = rec.read(buf, 0, frame)
                if (n <= 0) continue
                // 自己在唸結果：這段聲音不聽，免得把自己的話當成指令
                if (SystemClock.elapsedRealtime() < muteUntil) {
                    if (speech.size > 0 || vad.state == Vad.State.SPEAKING || vad.isDone) { speech.clear(); preRoll.clear(); vad = newVad() }
                    if (hearing) { hearing = false; main.post { bubble?.setState(BubbleState.LISTENING) } }
                    continue
                }
                val chunk = buf.copyOf(n)
                val rms = Vad.rms(chunk, n)
                val before = vad.state
                vad.feed(rms)
                val speaking = vad.state == Vad.State.SPEAKING
                if (before != Vad.State.SPEAKING && speaking) {
                    preRoll.forEach { speech.add(it) }
                    preRoll.clear()
                }
                if (speaking || vad.state == Vad.State.DONE_SPEECH || vad.state == Vad.State.DONE_MAX) speech.add(chunk)
                else { preRoll.addLast(chunk); if (preRoll.size > 10) preRoll.removeFirst() }
                if (speaking != hearing) {
                    hearing = speaking
                    main.post { bubble?.setState(if (speaking) BubbleState.HEARING else BubbleState.LISTENING) }
                }
                if (speaking && ++tick % 3 == 0) {
                    val lv = Vad.level(rms)
                    main.post { bubble?.setLevel(lv) }
                }
                if (vad.isDone) {
                    if (vad.heardSpeech && speech.size >= SAMPLE_RATE / 3) segments.trySend(speech.toArray())
                    speech.clear()
                    vad = newVad()
                    hearing = false
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "收音中斷", e)
            main.post { show("收音中斷：${e.javaClass.simpleName}") }
        } finally {
            runCatching { rec.stop() }
            rec.release()
        }
    }

    /** 指令很短：講完停 0.7 秒就算一句，一句最長 8 秒；不會因為一直沒人講話而結束 */
    private fun newVad() = Vad(endSilenceMs = 700, noSpeechTimeoutMs = Int.MAX_VALUE, maxUtteranceMs = 8_000)

    /**
     * 只有除錯版：把 files/command_feed/ 裡的 16 kHz 單聲道 WAV 當成聽到的一句話（模擬器沒辦法對麥克風講話，
     * 用 adb run-as 放檔案進來跑完整流程）。正式發佈的 release 版不會執行。
     */
    private suspend fun debugFeed() {
        val dir = java.io.File(filesDir, "command_feed").apply { mkdirs() }
        while (true) {
            kotlinx.coroutines.delay(1_000)
            val f = dir.listFiles { x -> x.name.endsWith(".wav") }?.minByOrNull { it.name } ?: continue
            val bytes = withContext(Dispatchers.IO) { f.readBytes() }
            f.delete()
            if (bytes.size <= 44) continue
            val pcm = ShortArray((bytes.size - 44) / 2) { i -> ((bytes[44 + i * 2].toInt() and 0xFF) or (bytes[45 + i * 2].toInt() shl 8)).toShort() }
            CommandMode.log("（除錯）讀入 ${f.name}")
            segments.trySend(pcm)
        }
    }

    /** 一句話：轉文字 → 判斷 → 執行 → 圓點顏色 */
    private suspend fun handle(pcm: ShortArray) {
        bubble?.setState(BubbleState.THINKING)
        val (text, online) = withContext(Dispatchers.IO) { transcribe(pcm) }
        if (text.isNullOrBlank()) {
            bubble?.setState(BubbleState.LISTENING)
            return
        }
        val heard = SttFixes.apply(text, SttFixes.parse(Graph.settings.sttFixes))
        CommandRules.modeSwitchCommand(heard)?.let { on ->
            if (!on) {
                bubble?.setLast(heard, "關閉指令模式")
                CommandMode.stop(this)
            } else bubble?.setState(BubbleState.LISTENING)
            return
        }
        if (CommandRules.isWake(heard)) {
            bubble?.setLast(heard, "叫出語音總控")
            bubble?.setState(BubbleState.LISTENING)
            val how = AssistantLauncher.launch(this) { CommandMode.log(it) }
            CommandMode.log("聽到喚醒詞，叫出語音總控（$how）")
            return
        }
        val outcome = try {
            Graph.orchestrator.command(heard, allowAi = online)
        } catch (e: Exception) {
            CommandOutcome.Failed(e.message ?: e.javaClass.simpleName)
        }
        val (state, result) = when (outcome) {
            CommandOutcome.Ignored -> BubbleState.NOT_COMMAND to "不是指令，沒有動作"
            is CommandOutcome.Done -> BubbleState.SUCCESS to outcome.summary.ifBlank { "完成" }
            is CommandOutcome.Failed -> BubbleState.FAILED to "失敗：${outcome.message}"
            is CommandOutcome.Blocked -> BubbleState.BLOCKED to "沒執行：${outcome.reason}"
        }
        if (CommandAutoOff.counts(outcome)) {
            scheduleAutoOff(CommandAutoOff.onCommand(autoOffAt, SystemClock.elapsedRealtime(), idleMs(), extendMs()))
        }
        bubble?.setLast(heard, result)
        // 先回到持續狀態「在聽」，再閃結果色：閃完圓點會回到閃之前的持續狀態（不能停在「處理中」）
        bubble?.setState(BubbleState.LISTENING)
        state?.let { bubble?.setState(it) }
        // 「不是指令」不寫紀錄（旁人講話也會被聽到，不留內容）
        if (outcome !is CommandOutcome.Ignored || tw.hoonsor.voicehub.BuildConfig.DEBUG) CommandMode.log("「$heard」→ $result")
        if (outcome is CommandOutcome.Done && outcome.speak && Graph.settings.commandSpeak) speakResult(result)
    }

    /** 唸查詢結果；唸的時候麥克風收到的聲音全部丟掉，唸完再多等 0.5 秒（回音） */
    @Volatile private var muteUntil = 0L

    private suspend fun speakResult(text: String) {
        muteUntil = Long.MAX_VALUE
        try {
            // 只用手機內建語音：行程可能有學校的事，不送雲端語音
            Graph.speaker.speak(text, Graph.settings.speechRate, allowCloud = false)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            CommandMode.log("唸不出來：${e.javaClass.simpleName}")
        } finally {
            muteUntil = SystemClock.elapsedRealtime() + 500
        }
    }

    /**
     * 轉文字：回傳（文字, 是不是線上轉的）。
     * 先線上：有 Groq key 就送 Groq，4 秒內沒回或失敗改用離線；只用離線：直接離線。
     * 離線引擎只有 LAB 版有；正式版選「只用離線」時不會有結果。
     */
    private suspend fun transcribe(pcm: ShortArray): Pair<String?, Boolean> {
        val s = Graph.settings
        if (CommandEngine.of(s.commandEngine) == CommandEngine.ONLINE_FIRST && s.hasGroq) {
            val wav = Wav.encode(toBytes(pcm), SAMPLE_RATE)
            val prompt = AssistantViewModel.sttPrompt(runCatching { Graph.registry.builtin.launchableApps().map { it.label } }.getOrDefault(emptyList()))
            val text = withTimeoutOrNull(CommandRules.ONLINE_TIMEOUT_MS) {
                runCatching { LlmClient.transcribe(s.groqBaseUrl, s.groqKey!!, s.sttModel, wav, prompt) }
                    .onFailure { CommandMode.log("線上轉文字失敗，改用離線：${it.message}") }
                    .getOrNull()
            }
            if (text != null) return AssistantViewModel.cleanTranscript(text) to true
        }
        if (!OfflineAsr.available) return null to false
        if (!OfflineAsr.load(this)) {
            CommandMode.log("離線辨識載入失敗")
            return null to false
        }
        return OfflineAsr.recognize(pcm, SAMPLE_RATE)?.let(CommandRules::fixOffline) to false
    }

    private fun toBytes(pcm: ShortArray): ByteArray {
        val out = ByteArray(pcm.size * 2)
        for (i in pcm.indices) {
            out[i * 2] = (pcm[i].toInt() and 0xFF).toByte()
            out[i * 2 + 1] = (pcm[i].toInt() shr 8 and 0xFF).toByte()
        }
        return out
    }

    private fun channel() {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "指令模式", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
    }

    private fun ongoing(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, CommandService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle("指令模式")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "關閉指令模式", stop).build())
            .build()
    }

    companion object {
        private const val TAG = "CommandService"
        const val SAMPLE_RATE = 16_000
        private const val CHANNEL = "command_mode"
        private const val ONGOING_ID = 7401
        private const val ACTION_STOP = "tw.hoonsor.voicehub.command.STOP"
        @Volatile var instance: CommandService? = null
    }
}

/** 不用一直搬陣列的 ShortArray 累加器 */
private class ShortArrayBuilder {
    private var data = ShortArray(16_000)
    var size = 0
        private set

    fun add(chunk: ShortArray) {
        if (size + chunk.size > data.size) data = data.copyOf(maxOf(data.size * 2, size + chunk.size))
        chunk.copyInto(data, size)
        size += chunk.size
    }

    fun toArray(): ShortArray = data.copyOf(size)
    fun clear() { size = 0 }
}
