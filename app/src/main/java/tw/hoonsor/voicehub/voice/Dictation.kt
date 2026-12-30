package tw.hoonsor.voicehub.voice

import android.content.Context
import tw.hoonsor.voicehub.Graph
import tw.hoonsor.voicehub.agent.SttFixes
import tw.hoonsor.voicehub.ai.AiException
import tw.hoonsor.voicehub.ai.LlmClient
import tw.hoonsor.voicehub.assistant.AssistantViewModel
import tw.hoonsor.voicehub.data.SttEngine

/**
 * 只把一段話轉成文字，不交給 AI 理解也不執行。引擎跟對話畫面同一個設定（Groq，沒有金鑰就用手機內建）。
 * 必須在主執行緒呼叫；取消協程就會停止收音。
 */
class Dictation(private val context: Context) {
    private val mic = MicRecorder()
    private var system: SystemStt? = null

    /** 講完了：馬上結束收音並轉文字 */
    fun stop() {
        mic.stop()
        system?.stop()
    }

    /** 失敗時的 message 可以直接給人看 */
    suspend fun listen(onLevel: (Float) -> Unit, onPartial: (String) -> Unit, onTranscribing: () -> Unit): Result<String> {
        val s = Graph.settings
        val heard = if (s.hasGroq && s.sttEngine == SttEngine.GROQ) groq(onLevel, onTranscribing) else {
            val stt = SystemStt(context).also { system = it }
            try { stt.listen(onLevel, onPartial) } finally { system = null }
        }
        return heard.map { SttFixes.apply(it, SttFixes.parse(s.sttFixes)) }
    }

    private suspend fun groq(onLevel: (Float) -> Unit, onTranscribing: () -> Unit): Result<String> = when (val r = mic.record(onLevel)) {
        is Recording.Failed -> fail(r.message)
        Recording.Silence -> fail("沒聽到聲音，再按一次麥克風")
        is Recording.Speech -> {
            onTranscribing()
            val s = Graph.settings
            try {
                val text = AssistantViewModel.cleanTranscript(LlmClient.transcribe(s.groqBaseUrl, s.groqKey!!, s.sttModel, r.wav, PROMPT))
                if (text.isBlank()) fail("沒聽清楚，請再說一次") else Result.success(text)
            } catch (e: AiException) {
                fail("語音轉文字失敗：${e.message}")
            }
        }
    }

    private fun fail(why: String): Result<String> = Result.failure(IllegalStateException(why))

    private companion object {
        /** Whisper 會模仿提示的寫法，所以要有全形標點（原因見 AssistantViewModel.STT_PROMPT） */
        const val PROMPT = "以下是台灣繁體中文，描述想做的影片或圖片，句子都加上全形標點符號。例如：做一支圖書館週的開場，主角是一顆蘋果和一本書，最後出現「來圖書館坐坐」。"
    }
}
