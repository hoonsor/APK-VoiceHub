package tw.hoonsor.voicehub.command

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineZipformer2CtcModelConfig

/**
 * 離線語音辨識（LAB 版）：sherpa-onnx 串流 Zipformer2 CTC 中文小模型（int8，約 26 MB），
 * 在手機本機跑、不連網。模型由 tools/fetch-wakeword.sh 下載到 assets/asr/。
 *
 * 呼叫端已用 VAD 切好一整句（16 kHz 單聲道 16-bit PCM），[recognize] 同步辨識整句，
 * 要在背景執行緒呼叫。模型輸出簡體字，這裡用 [ZhConvert] 轉成台灣繁體；英文詞（例如 YouTube）認不出來。
 */
object OfflineAsr {
    private const val TAG = "OfflineAsr"
    private const val DIR = "asr"
    private const val MODEL_RATE = 16_000
    /** 句尾補的靜音長度：讓串流模型把最後幾個字吐出來 */
    private const val TAIL_SECONDS = 0.3f

    val available: Boolean = true

    private val lock = Any()
    @Volatile private var recognizer: OnlineRecognizer? = null

    /** 載入模型（可重複呼叫，已載入就直接 true）；失敗回 false 並記錄原因 */
    fun load(ctx: Context): Boolean {
        recognizer?.let { return true }
        synchronized(lock) {
            recognizer?.let { return true }
            ZhConvert.init(ctx.applicationContext)
            return runCatching {
                OnlineRecognizer(ctx.applicationContext.assets, config())
            }.onSuccess { recognizer = it }
                .onFailure { Log.w(TAG, "離線辨識模型載入失敗", it) }
                .isSuccess
        }
    }

    /**
     * 同步辨識一整句。回傳已轉繁體、trim 過的文字；沒載入、空句或辨識不出來回 null。
     * 每次建立新的 stream，用完就 release。
     */
    fun recognize(pcm: ShortArray, sampleRate: Int = 16_000): String? {
        if (pcm.isEmpty()) return null
        synchronized(lock) {
            val rec = recognizer ?: return null
            return runCatching {
                val stream = rec.createStream()
                try {
                    val samples = FloatArray(pcm.size) { pcm[it] / 32768f }
                    stream.acceptWaveform(samples, sampleRate)
                    stream.acceptWaveform(FloatArray((sampleRate * TAIL_SECONDS).toInt()), sampleRate)
                    stream.inputFinished()
                    while (rec.isReady(stream)) rec.decode(stream)
                    rec.getResult(stream).text
                } finally {
                    stream.release()
                }
            }.onFailure { Log.w(TAG, "離線辨識失敗", it) }
                .getOrNull()
                ?.let { ZhConvert.toTraditional(it).trim() }
                ?.takeIf { it.isNotEmpty() }
        }
    }

    fun release() {
        synchronized(lock) {
            recognizer?.release()
            recognizer = null
        }
    }

    private fun config() = OnlineRecognizerConfig(
        featConfig = FeatureConfig(sampleRate = MODEL_RATE, featureDim = 80),
        modelConfig = OnlineModelConfig(
            zipformer2Ctc = OnlineZipformer2CtcModelConfig(model = "$DIR/model.int8.onnx"),
            tokens = "$DIR/tokens.txt",
            numThreads = 2,
        ),
        enableEndpoint = false,
    )
}
