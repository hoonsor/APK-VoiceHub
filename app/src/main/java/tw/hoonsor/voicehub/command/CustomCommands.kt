package tw.hoonsor.voicehub.command

import org.json.JSONArray
import org.json.JSONObject

/**
 * 自訂語音指令（倬 2026-12-06）：自己定說法，綁到任何一個 APP 開放的動作（Hoonsor Agent API）。
 * 存在設定 "customCommands"（JSON 陣列），會跟著設定一起備份。
 * 比對只在手機上做、不問 AI：說法去掉標點與「幫我／請」「吧／一下」之後要完全一樣，避免聊天誤觸。
 * 純邏輯，JVM 測試見 CustomCommandsTest。
 */
data class CustomCommand(
    val id: String,
    /** 說法，可以有好幾個 */
    val phrases: List<String>,
    /** 目標 APP 的套件名（語音總控自己的動作用自己的套件名） */
    val target: String,
    val action: String,
    val params: JSONObject = JSONObject(),
    val enabled: Boolean = true,
    /** 設定頁顯示用：APP 名稱與動作標題（目錄讀不到時也看得懂綁了什麼） */
    val appLabel: String = "",
    val actionTitle: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("phrases", JSONArray(phrases))
        .put("target", target)
        .put("action", action)
        .put("params", params)
        .put("enabled", enabled)
        .put("appLabel", appLabel)
        .put("actionTitle", actionTitle)

    companion object {
        fun fromJson(j: JSONObject) = CustomCommand(
            id = j.optString("id").ifBlank { java.util.UUID.randomUUID().toString() },
            phrases = j.optJSONArray("phrases")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
                .map { it.trim() }.filter { it.isNotEmpty() },
            target = j.optString("target"),
            action = j.optString("action"),
            params = j.optJSONObject("params") ?: JSONObject(),
            enabled = j.optBoolean("enabled", true),
            appLabel = j.optString("appLabel"),
            actionTitle = j.optString("actionTitle"),
        )
    }
}

object CustomCommands {
    const val MIN_PHRASE_LEN = 2

    fun parse(json: String): List<CustomCommand> = runCatching {
        val a = JSONArray(json.ifBlank { "[]" })
        (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(CustomCommand::fromJson) }
            .filter { it.target.isNotBlank() && it.action.isNotBlank() }
    }.getOrDefault(emptyList())

    fun serialize(list: List<CustomCommand>): String = JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()

    /** 輸入框的說法：用「、」、逗號或換行分開 */
    fun splitPhrases(text: String): List<String> =
        text.split(Regex("[、，,\\n]")).map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    private val leading = Regex("^(?:幫我|請你|請|麻煩你|麻煩|給我)+")
    private val trailing = Regex("(?:一下|好嗎|好不好|吧|喔|啦|了)+$")

    /** 比對用的樣子：去標點、去開頭的「幫我／請」、去結尾的「一下／吧」 */
    fun key(text: String): String {
        val t = CommandRules.normalize(text).lowercase()
        return t.replace(leading, "").replace(trailing, "")
    }

    /** 說法太短（去掉客套話後少於 2 個字）不能用 */
    fun phraseTooShort(phrase: String): Boolean = key(phrase).length < MIN_PHRASE_LEN

    /** 找符合的自訂指令（只看啟用的）；多個符合取清單裡第一個 */
    fun match(text: String, list: List<CustomCommand>): CustomCommand? {
        val k = key(text)
        if (k.length < MIN_PHRASE_LEN) return null
        return list.firstOrNull { c -> c.enabled && c.phrases.any { key(it) == k } }
    }

    /** 跟別的自訂指令重複的說法（設定頁提醒用）；exceptId 是正在編輯的那一筆 */
    fun duplicates(phrases: List<String>, list: List<CustomCommand>, exceptId: String?): List<String> =
        phrases.filter { p -> list.any { c -> c.id != exceptId && c.phrases.any { key(it) == key(p) } } }

    /**
     * 參數輸入框的文字轉成 JSON 值：依動作宣告的型別（integer／number／boolean／string）。
     * 轉不過去回 null，設定頁會提示。
     */
    fun coerce(type: String, raw: String): Any? {
        val v = raw.trim()
        return when (type) {
            "integer" -> v.toIntOrNull()
            "number" -> v.toDoubleOrNull()
            "boolean" -> when (v.lowercase()) {
                "true", "是", "開", "對", "1" -> true
                "false", "否", "關", "錯", "0" -> false
                else -> null
            }
            else -> v
        }
    }
}
