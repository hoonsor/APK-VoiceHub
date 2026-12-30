package tw.hoonsor.voicehub.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** STT 引擎 */
enum class SttEngine(val label: String) { GROQ("Groq Whisper（準確）"), SYSTEM("Android 內建（免費、離線可用）") }

/**
 * 設定（SharedPreferences "settings"）。API key 另存在 "vault"，以 Keystore AES-GCM 加密，
 * 系統備份規則排除 vault（換機後 Keystore 金鑰不存在，備份過去也解不開）。
 */
class Settings(context: Context) {
    private val p: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val vault = KeyVault(context)

    // ---- AI 主力（OpenAI 相容 Chat Completions） ----
    var llmBaseUrl: String
        get() = p.getString("llmBaseUrl", DEFAULT_LLM_BASE) ?: DEFAULT_LLM_BASE
        set(v) = p.edit().putString("llmBaseUrl", v.trim()).apply()
    var llmModel: String
        get() = p.getString("llmModel", DEFAULT_LLM_MODEL) ?: DEFAULT_LLM_MODEL
        set(v) = p.edit().putString("llmModel", v.trim()).apply()
    var llmKey: String?
        get() = vault.get("llmKey")
        set(v) = vault.put("llmKey", v)

    // ---- Groq：語音轉文字＋AI 備援 ----
    var groqKey: String?
        get() = vault.get("groqKey")
        set(v) = vault.put("groqKey", v)
    var groqBaseUrl: String
        get() = p.getString("groqBaseUrl", DEFAULT_GROQ_BASE) ?: DEFAULT_GROQ_BASE
        set(v) = p.edit().putString("groqBaseUrl", v.trim()).apply()
    var sttModel: String
        get() = p.getString("sttModel", DEFAULT_STT_MODEL) ?: DEFAULT_STT_MODEL
        set(v) = p.edit().putString("sttModel", v.trim()).apply()
    var fallbackModel: String
        get() = p.getString("fallbackModel", DEFAULT_FALLBACK_MODEL) ?: DEFAULT_FALLBACK_MODEL
        set(v) = p.edit().putString("fallbackModel", v.trim()).apply()
    var fallbackEnabled: Boolean
        get() = p.getBoolean("fallbackEnabled", true)
        set(v) = p.edit().putBoolean("fallbackEnabled", v).apply()

    var sttEngine: SttEngine
        get() = runCatching { SttEngine.valueOf(p.getString("sttEngine", SttEngine.GROQ.name)!!) }.getOrDefault(SttEngine.GROQ)
        set(v) = p.edit().putString("sttEngine", v.name).apply()

    // ---- 對話 ----
    var ttsEnabled: Boolean
        get() = p.getBoolean("ttsEnabled", true)
        set(v) = p.edit().putBoolean("ttsEnabled", v).apply()
    var speechRate: Float
        get() = p.getFloat("speechRate", 1.1f)
        set(v) = p.edit().putFloat("speechRate", v).apply()
    /** 導航沒指定交通方式時用這個（BuiltinCatalog.NAV_MODES 其中之一） */
    var navMode: String
        get() = p.getString("navMode", "motorcycle") ?: "motorcycle"
        set(v) = p.edit().putString("navMode", v).apply()
    /** 常用地點，每行「名稱=地點」（例如 家=某地標）；只存在手機上，AI 只看得到名稱 */
    var places: String
        get() = p.getString("places", "") ?: ""
        set(v) = p.edit().putString("places", v.trim()).apply()
    /** 朗讀引擎套件名；null＝系統預設引擎 */
    var ttsEngine: String?
        get() = p.getString("ttsEngine", null)
        set(v) = p.edit().putString("ttsEngine", v).apply()
    /** 朗讀聲音名稱（TextToSpeech Voice.name）；null＝台灣中文預設聲音 */
    var ttsVoice: String?
        get() = p.getString("ttsVoice", null)
        set(v) = p.edit().putString("ttsVoice", v).apply()
    /** 用 MiniMax 雲端聲音唸回覆（跟 69 號影片專案同一個聲音）；沒網路或失敗時退回內建朗讀 */
    var cloudVoice: Boolean
        get() = p.getBoolean("cloudVoice", true)
        set(v) = p.edit().putBoolean("cloudVoice", v).apply()
    var cloudVoiceId: String
        get() = p.getString("cloudVoiceId", null)?.ifBlank { null } ?: tw.hoonsor.voicehub.voice.CloudVoice.DEFAULT_VOICE
        set(v) = p.edit().putString("cloudVoiceId", v.trim()).apply()
    var cloudVoiceModel: String
        get() = p.getString("cloudVoiceModel", null)?.ifBlank { null } ?: tw.hoonsor.voicehub.voice.CloudVoice.DEFAULT_MODEL
        set(v) = p.edit().putString("cloudVoiceModel", v.trim()).apply()
    /** 聽錯對照表，每行「聽成=正確」（例如 泰斯蓋爾=Tailscale）；轉文字後先替換再處理 */
    var sttFixes: String
        get() = p.getString("sttFixes", "") ?: ""
        set(v) = p.edit().putString("sttFixes", v.trim()).apply()

    /** 按鈕面板（JSON，見 panel.PanelConfig；圖示資料也在裡面） */
    var panelConfig: String
        get() = p.getString("panelConfig", "{}") ?: "{}"
        set(v) = p.edit().putString("panelConfig", v).apply()

    /** 自訂語音指令（JSON 陣列，見 command.CustomCommands） */
    var customCommands: String
        get() = p.getString("customCommands", "[]") ?: "[]"
        set(v) = p.edit().putString("customCommands", v).apply()
    /** 音量鍵手勢叫出（常駐待命服務） */
    var volumeGesture: Boolean
        get() = p.getBoolean("volumeGesture", false)
        set(v) = p.edit().putBoolean("volumeGesture", v).apply()
    /** VolumePattern 名稱 */
    var volumePattern: String
        get() = p.getString("volumePattern", "UP_DOWN_UP") ?: "UP_DOWN_UP"
        set(v) = p.edit().putString("volumePattern", v).apply()
    /** VolumeSpeed 名稱：3 下要多快按完 */
    /** 螢幕關掉後幾分鐘內音量鍵還能用（播無聲音訊，期間不深度休眠）：0＝關、-1＝一直；預設 10 分鐘 */
    /** 指令模式：查詢型指令（查行程等）的結果唸出來（倬 2026-12-12） */
    var commandSpeak: Boolean
        get() = p.getBoolean("commandSpeak", true)
        set(v) = p.edit().putBoolean("commandSpeak", v).apply()

    /** 接藍牙時，指令模式開啟、關閉用語音告知（倬 2026-12-24） */
    var commandCue: Boolean
        get() = p.getBoolean("commandCue", true)
        set(v) = p.edit().putBoolean("commandCue", v).apply()

    /** 指令模式打開後幾分鐘沒說指令就自動關閉；0＝不自動關閉（倬 2026-12-19，預設 1） */
    var commandIdleMinutes: Int
        get() = p.getInt("commandIdleMinutes", tw.hoonsor.voicehub.command.CommandAutoOff.DEF_IDLE_MIN)
        set(v) = p.edit().putInt("commandIdleMinutes", v).apply()
    /** 說了指令後關閉期限延長到幾分鐘後（預設 3） */
    var commandExtendMinutes: Int
        get() = p.getInt("commandExtendMinutes", tw.hoonsor.voicehub.command.CommandAutoOff.DEF_EXTEND_MIN)
        set(v) = p.edit().putInt("commandExtendMinutes", v).apply()

    var volumeScreenOffMinutes: Int
        get() = p.getInt("volumeScreenOffMinutes", 0)
        set(v) = p.edit().putInt("volumeScreenOffMinutes", v).apply()

    var volumeSpeed: String
        get() = p.getString("volumeSpeed", "FAST") ?: "FAST"
        set(v) = p.edit().putString("volumeSpeed", v).apply()
    /** 音量鍵快捷動作（JSON 陣列，見 voice.VolumeBindings）：某個按法直接執行某個 APP 的動作 */
    var volumeBindings: String
        get() = p.getString("volumeBindings", "[]") ?: "[]"
        set(v) = p.edit().putString("volumeBindings", v).apply()
    /** 有開著的快捷動作 */
    val hasVolumeBindings: Boolean
        get() = tw.hoonsor.voicehub.voice.VolumeBindings.parse(volumeBindings).any { it.enabled }
    /** 音量鍵待命要不要跑：叫出語音總控開著，或有開著的快捷動作 */
    val volumeListening: Boolean
        get() = volumeGesture || hasVolumeBindings
    /** 音量鍵的無障礙服務曾經開過；之後發現被關掉（ColorOS 更新 APP 後常這樣）就提醒一次 */
    var volumeA11yWasOn: Boolean
        get() = p.getBoolean("volumeA11yWasOn", false)
        set(v) = p.edit().putBoolean("volumeA11yWasOn", v).apply()

    // ---- 指令模式（F32） ----
    /** 指令模式開著（服務被系統收掉時用來提醒倬重開） */
    var commandOn: Boolean
        get() = p.getBoolean("commandOn", false)
        set(v) = p.edit().putBoolean("commandOn", v).apply()
    /** 辨識方式：CommandEngine 的名稱（預設先線上後離線，倬 2026-12-02） */
    var commandEngine: String
        get() = p.getString("commandEngine", null) ?: "ONLINE_FIRST"
        set(v) = p.edit().putString("commandEngine", v).apply()

    // ---- 喚醒詞（只有 LAB 版有引擎） ----
    var wakeEnabled: Boolean
        get() = p.getBoolean("wakeEnabled", false)
        set(v) = p.edit().putBoolean("wakeEnabled", v).apply()
    /** 預設只在充電時聽：麥克風一直開著會耗電 */
    var wakeChargingOnly: Boolean
        get() = p.getBoolean("wakeChargingOnly", true)
        set(v) = p.edit().putBoolean("wakeChargingOnly", v).apply()
    var wakePreset: String
        get() = p.getString("wakePreset", "HEY_JARVIS") ?: "HEY_JARVIS"
        set(v) = p.edit().putString("wakePreset", v).apply()
    /** 螢幕鎖定時，音量鍵手勢與喚醒詞要不要叫出：OFF／UNLOCK（亮螢幕、先解鎖）／DIRECT（直接在鎖定畫面上對話） */
    var lockLaunch: String
        get() = p.getString("lockLaunch", "UNLOCK") ?: "UNLOCK"
        set(v) = p.edit().putString("lockLaunch", v).apply()
    var wakeSensitivity: String
        get() = p.getString("wakeSensitivity", "MEDIUM") ?: "MEDIUM"
        set(v) = p.edit().putString("wakeSensitivity", v).apply()
    /** 回覆後自動再聽（連續對話） */
    var autoListen: Boolean
        get() = p.getBoolean("autoListen", false)
        set(v) = p.edit().putBoolean("autoListen", v).apply()
    /** 動作成功、畫面跳到別的 APP 後自動關閉對話視窗 */
    var autoClose: Boolean
        get() = p.getBoolean("autoClose", true)
        set(v) = p.edit().putBoolean("autoClose", v).apply()

    // ---- 每日行程提醒（只在手機上整理與朗讀，不送 AI） ----
    var briefEnabled: Boolean
        get() = p.getBoolean("briefEnabled", false)
        set(v) = p.edit().putBoolean("briefEnabled", v).apply()
    /** 每天幾點唸，從午夜算起的分鐘數（預設 21:00） */
    var briefMinute: Int
        get() = p.getInt("briefMinute", 21 * 60)
        set(v) = p.edit().putInt("briefMinute", v.coerceIn(0, 24 * 60 - 1)).apply()
    /** 從哪天開始唸：0＝今天、1＝明天（預設明天，與 v0.12.0 以前相同） */
    /** 星期六、日的播報時間（分鐘）；-1＝跟平日一樣（倬 2026-12-13：週末會晚起） */
    var briefWeekendMinute: Int
        get() = p.getInt("briefWeekendMinute", -1)
        set(v) = p.edit().putInt("briefWeekendMinute", if (v < 0) -1 else v.coerceIn(0, 24 * 60 - 1)).apply()

    var briefStart: Int
        get() = p.getInt("briefStart", 1).coerceIn(0, 1)
        set(v) = p.edit().putInt("briefStart", v.coerceIn(0, 1)).apply()
    /** 連續唸幾天，1～3 天（預設 1） */
    var briefDays: Int
        get() = p.getInt("briefDays", 1).coerceIn(1, 3)
        set(v) = p.edit().putInt("briefDays", v.coerceIn(1, 3)).apply()
    /** 星期六、日的行程也唸 */
    var briefWeekend: Boolean
        get() = p.getBoolean("briefWeekend", true)
        set(v) = p.edit().putBoolean("briefWeekend", v).apply()
    /** 明天沒有行程時也唸「明天沒有行程」 */
    var briefWhenEmpty: Boolean
        get() = p.getBoolean("briefWhenEmpty", true)
        set(v) = p.edit().putBoolean("briefWhenEmpty", v).apply()
    /** 最後一次定時播報的鍵（[tw.hoonsor.voicehub.calendar.DailyBrief.fireKey]），同一天同一個時間只唸一次 */
    var briefLastKey: String?
        get() = p.getString("briefLastKey", null)
        set(v) { p.edit().putString("briefLastKey", v).commit() } // commit：觸發後服務可能很快被系統收掉
    /** 已經發過「沒唸到」通知的鍵，同一次只提醒一次 */
    var briefMissedKey: String?
        get() = p.getString("briefMissedKey", null)
        set(v) = p.edit().putString("briefMissedKey", v).apply()
    /** 行程用 MiniMax 雲端聲音唸（預設關：行程內容會送到 MiniMax 國際版） */
    var briefCloudVoice: Boolean
        get() = p.getBoolean("briefCloudVoice", false)
        set(v) = p.edit().putBoolean("briefCloudVoice", v).apply()
    /** 行程唸完接著唸天氣（要裝倬的天氣；沒裝或沒回應就只唸行程） */
    var briefWeather: Boolean
        get() = p.getBoolean("briefWeather", true)
        set(v) = p.edit().putBoolean("briefWeather", v).apply()
    /** 不要唸的行事曆 id */
    var briefExcluded: Set<Long>
        get() = p.getStringSet("briefExcluded", emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }.toSet()
        set(v) = p.edit().putStringSet("briefExcluded", v.map { it.toString() }.toSet()).apply()

    /** 用說的新增行程時寫到哪個行事曆；-1＝自動（第一個帳號的主要行事曆） */
    var calWriteId: Long
        get() = p.getLong("calWriteId", -1L)
        set(v) = p.edit().putLong("calWriteId", v).apply()

    // ---- 語音派工（利姆路 raphael-dispatch，經 Tailscale，不需金鑰） ----
    var dispatchBaseUrl: String
        get() = p.getString("dispatchBaseUrl", DEFAULT_DISPATCH_BASE) ?: DEFAULT_DISPATCH_BASE
        set(v) = p.edit().putString("dispatchBaseUrl", v.trim()).apply()

    // ---- 海報工坊（65 號閘道，經 Tailscale，分享圖片時用） ----
    var workshopBaseUrl: String
        get() = p.getString("workshopBaseUrl", DEFAULT_WORKSHOP_BASE) ?: DEFAULT_WORKSHOP_BASE
        set(v) = p.edit().putString("workshopBaseUrl", v.trim()).apply()

    // ---- 喜好收件匣（101 號，經 Tailscale；分享影片連結、遊戲畫面時用） ----
    var inboxBaseUrl: String
        get() = p.getString("inboxBaseUrl", DEFAULT_INBOX_BASE) ?: DEFAULT_INBOX_BASE
        set(v) = p.edit().putString("inboxBaseUrl", v.trim()).apply()

    // ---- 工坊小工具（F53，電腦 A 上選風格、說需求的網站，經 Tailscale） ----
    fun studioUrl(s: tw.hoonsor.voicehub.studio.Studio): String = p.getString("studioUrl_${s.key}", null)?.ifBlank { null } ?: s.defaultUrl
    fun setStudioUrl(s: tw.hoonsor.voicehub.studio.Studio, url: String) = p.edit().putString("studioUrl_${s.key}", url.trim()).apply()

    // ---- 語音總機（40-利姆路 session-bridge，電腦 A，經 Tailscale，不需金鑰） ----
    var bridgeBaseUrl: String
        get() = p.getString("bridgeBaseUrl", DEFAULT_BRIDGE_BASE) ?: DEFAULT_BRIDGE_BASE
        set(v) = p.edit().putString("bridgeBaseUrl", v.trim()).apply()
    /**
     * 讓 AI 看電腦對話內容（v0.41.0，預設開）：切換／問狀況後，倬追問時把電腦端附的對話內容交給 AI，
     * 並讓 AI 能呼叫 bridge_ask 問電腦。關掉時都不給（固定句型「問它…」照常可用，那是電腦上的 Claude 回答）。
     */
    var bridgeAiContext: Boolean
        get() = p.getBoolean("bridgeAiContext", true)
        set(v) = p.edit().putBoolean("bridgeAiContext", v).apply()

    /** 分享畫面上次選的目標（ShareTarget.key） */
    var lastShareTarget: String?
        get() = p.getString("lastShareTarget", null)
        set(v) = p.edit().putString("lastShareTarget", v).apply()

    val hasLlm get() = !llmKey.isNullOrBlank()
    val hasGroq get() = !groqKey.isNullOrBlank()
    /** 雲端聲音要用 MiniMax 的金鑰：AI 主力設成 MiniMax 才有 */
    val minimaxKey: String? get() = llmKey?.takeIf { it.isNotBlank() && llmBaseUrl.contains("minimax", ignoreCase = true) }

    companion object {
        const val DEFAULT_LLM_BASE = "https://api.minimax.io/v1"
        const val DEFAULT_LLM_MODEL = "MiniMax-M3"
        const val DEFAULT_GROQ_BASE = "https://api.groq.com/openai/v1"
        const val DEFAULT_STT_MODEL = "whisper-large-v3"
        const val DEFAULT_FALLBACK_MODEL = "llama-3.3-70b-versatile"
        const val DEFAULT_DISPATCH_BASE = "https://hoonsoropenclaw.tail71361e.ts.net"
        const val DEFAULT_WORKSHOP_BASE = "https://desktop-5dm4edt.tail71361e.ts.net:8443"
        const val DEFAULT_INBOX_BASE = "https://desktop-5dm4edt.tail71361e.ts.net:8444"
        const val DEFAULT_BRIDGE_BASE = "https://desktop-5dm4edt.tail71361e.ts.net:8781"
    }
}

/** Android Keystore AES-GCM 加密的小型金庫 */
class KeyVault(context: Context) {
    private val p = context.getSharedPreferences("vault", Context.MODE_PRIVATE)

    fun get(name: String): String? = p.getString(name, null)?.let { decrypt(it) }

    fun put(name: String, value: String?) {
        if (value.isNullOrBlank()) p.edit().remove(name).apply()
        else p.edit().putString(name, encrypt(value.trim())).apply()
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return gen.generateKey()
    }

    private fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val iv = c.iv
        val enc = c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv + enc, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String? = runCatching {
        val all = Base64.decode(stored, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, all.copyOfRange(0, 12)))
        String(c.doFinal(all.copyOfRange(12, all.size)), Charsets.UTF_8)
    }.getOrNull()

    private companion object {
        const val ALIAS = "voicehub_vault"
    }
}
