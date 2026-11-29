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
    LOW("低（不容易誤觸）", 0.35f),
    MEDIUM("中", 0.25f),
    HIGH("高（容易叫醒）", 0.15f),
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

    /** [tokens] 全部在模型的 token 表裡才能用；回傳缺少的 token */
    fun missingTokens(p: WakePreset, modelTokens: Set<String>): List<String> =
        p.tokens.split(' ').filter { it.isNotBlank() && it !in modelTokens }

    /** 模型 tokens.txt 的每一行是「token 編號」 */
    fun parseTokens(text: String): Set<String> =
        text.lineSequence().mapNotNull { it.trim().split(Regex("\\s+")).firstOrNull()?.takeIf(String::isNotEmpty) }.toSet()
}
