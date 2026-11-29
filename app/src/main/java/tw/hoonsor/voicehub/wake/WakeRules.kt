package tw.hoonsor.voicehub.wake

/**
 * 喚醒詞的共用規則（正式版、LAB 版都編進來；只有 LAB 版有偵測引擎，見各 flavor 的 WakeFeature）。
 * 引擎：sherpa-onnx 關鍵字偵測＋wenetspeech 中文模型，全部在手機上跑，不錄音存檔、不連網。
 */

/** 喚醒詞。[tokens] 是模型的拼音單位（聲母＋帶聲調韻母），必須都在模型的 tokens.txt 裡 */
enum class WakePreset(val label: String, val tokens: String, val note: String) {
    HEY_JARVIS("嘿，賈維斯", "h ēi j iǎ w éi s ī", "最不容易誤觸（建議）"),
    JARVIS("賈維斯", "j iǎ w éi s ī", "比較好叫醒，但聊天提到時也會被叫出"),
    ;

    companion object {
        fun of(name: String?) = entries.firstOrNull { it.name == name } ?: HEY_JARVIS
    }
}

/** 靈敏度：數字是模型的觸發門檻，越低越容易觸發（也越容易誤觸） */
enum class WakeSensitivity(val label: String, val threshold: Float) {
    LOW("低（不容易誤觸）", 0.30f),
    MEDIUM("中", 0.20f),
    HIGH("高", 0.12f),
    MAX("最高（很容易叫醒）", 0.06f),
    ;

    companion object {
        fun of(name: String?) = entries.firstOrNull { it.name == name } ?: MEDIUM
    }
}

object WakeRules {
    /** 觸發後這段時間內不再觸發（同一句話的尾巴、對話畫面剛關掉時的回音） */
    const val COOLDOWN_MS = 3_000L

    /** 給引擎的關鍵字字串：「拼音 @名稱」 */
    fun keywordLine(p: WakePreset) = "${p.tokens} @${p.name}"

    /** 引擎的 keywords.txt：所有預設都列進去（建立串流時再挑一個） */
    fun keywordsFile(): String = WakePreset.entries.joinToString("\n") { keywordLine(it) } + "\n"

    /**
     * 現在要不要開麥克風聽喚醒詞：功能開著、對話畫面沒開（它自己要用麥克風）、
     * 不在通話中；選了「只在充電時」就還要正在充電。
     */
    fun shouldListen(enabled: Boolean, chargingOnly: Boolean, charging: Boolean, assistantOpen: Boolean, inCall: Boolean): Boolean =
        enabled && !assistantOpen && !inCall && (!chargingOnly || charging)

    /**
     * 診斷用的寬鬆門檻：用這個門檻偵測到、正式門檻卻沒觸發，就算「差一點」。
     * 差一點的次數多，代表調高靈敏度有用；很少，代表是收音（距離、噪音）的問題。
     */
    const val LOOSE_THRESHOLD = 0.03f

    /** 寬鬆偵測後這段時間內正式門檻也觸發，就不算差一點 */
    const val NEAR_MISS_WINDOW_MS = 1_500L

    /** 0.1 秒聲音的音量（dBFS，0 是最大聲，-90 是無聲） */
    fun levelDb(samples: FloatArray, n: Int): Double {
        if (n <= 0) return -90.0
        var sum = 0.0
        for (i in 0 until n) sum += samples[i] * samples[i]
        val rms = kotlin.math.sqrt(sum / n)
        return if (rms < 3e-5) -90.0 else 20 * kotlin.math.log10(rms)
    }

    /** 給倬看的音量說明：說話時要到 -35 dB 以上，引擎才聽得清楚 */
    fun levelWord(db: Double): String = when {
        db > -20 -> "很大聲"
        db > -35 -> "清楚"
        db > -50 -> "偏小（離手機近一點）"
        else -> "幾乎沒聲音"
    }

    /** [tokens] 全部在模型的 token 表裡才能用；回傳缺少的 token */
    fun missingTokens(p: WakePreset, modelTokens: Set<String>): List<String> =
        p.tokens.split(' ').filter { it.isNotBlank() && it !in modelTokens }

    /** 模型 tokens.txt 的每一行是「token 編號」 */
    fun parseTokens(text: String): Set<String> =
        text.lineSequence().mapNotNull { it.trim().split(Regex("\\s+")).firstOrNull()?.takeIf(String::isNotEmpty) }.toSet()
}
