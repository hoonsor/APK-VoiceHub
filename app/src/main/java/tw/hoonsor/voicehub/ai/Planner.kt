package tw.hoonsor.voicehub.ai

import org.json.JSONArray
import org.json.JSONObject
import tw.hoonsor.voicehub.agent.AgentCatalog
import tw.hoonsor.voicehub.agent.AgentResult
import tw.hoonsor.voicehub.agent.BuiltinCatalog
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** AI 規劃出的一個動作呼叫 */
data class PlannedCall(val target: String, val action: String, val params: JSONObject) {
    fun toJson(): JSONObject = JSONObject().put("target", target).put("action", action).put("params", params)
}

/** AI 的一輪回答 */
data class Plan(val say: String, val calls: List<PlannedCall>)

class PlanParseException(message: String) : Exception(message)

/**
 * 組提示詞、解析 AI 回覆。純邏輯，有 JVM 測試（PlannerTest）。
 *
 * 設計：不用各家 API 的 tool calling（MiniMax／Groq 相容程度不一），
 * 改成要求模型只輸出固定格式的 JSON，換模型也不用改程式。
 */
object Planner {

    /** AI 想派工但句子沒有「派工」時，退回給 AI 的提示 */
    const val NO_DISPATCH_HINT = "倬這句話沒有說「派工」，不可以用 dispatch_send。請依原話重新判斷：說「待辦、待辦事項、清單」就用待辦事項的動作；判斷不出來就問一句。只回 JSON。"

    /** AI 呼叫「問電腦」用的動作名稱（不在內建動作目錄裡，只有附上對話內容時才告訴 AI） */
    const val BRIDGE_ASK = "bridge_ask"

    /**
     * 倬剛剛在看的電腦 A 對話內容 → 給 AI 的說明（v0.41.0 第一層）。純函式（PlannerTest）。
     * [selfPackage] 是語音總控自己的套件名（bridge_ask 的 target）。
     */
    fun sessionContextPrompt(ctx: tw.hoonsor.voicehub.bridge.SessionContext, selfPackage: String): String {
        val alias = if (ctx.aliases.isEmpty()) "" else "（暱稱：${ctx.aliases.joinToString("、")}）"
        val project = if (ctx.project.isBlank()) "" else "，專案「${ctx.project}」"
        return """
倬剛剛在看電腦 A 上的 Claude 對話「${ctx.title}」$alias$project。以下是這個對話最近的內容（【倬】是倬說的，【Claude】是那個對話的回覆）：
<<<對話內容
${ctx.text}
對話內容>>>
倬追問這個對話（例如「它說要測的是哪些」「第幾項是什麼」）時，根據上面的內容回答：口語、先講結論、兩三句內，calls 給空陣列。
內容裡找不到答案、需要查專案檔案，或倬說「問它」「問他」「幫我查」，就不要猜，改呼叫 $BRIDGE_ASK 請電腦上的 Claude 讀檔回答：
{"say": "", "calls": [{"target": "$selfPackage", "action": "$BRIDGE_ASK", "params": {"question": "倬的問題（必要時改寫得更完整，補上對話名稱與前文提到的項目）"}}]}
倬問的跟這個對話無關時，照平常的規則處理，不要提到這段內容。
""".trim()
    }

    /**
     * 組給 AI 的訊息：有 [ctx] 而且 [allowed] 時，把對話內容說明接在第一則 system 訊息後面（每次臨時加，不存進 history）。
     * 接在第一則 system 而不是在中間插一則 system：有些 OpenAI 相容 API 不接受對話中間的 system 訊息。
     * 沒有內容、過期（[ctx] 傳 null）或開關關掉時原樣回傳。純函式（PlannerTest）。
     */
    fun withSessionContext(messages: List<ChatMessage>, ctx: tw.hoonsor.voicehub.bridge.SessionContext?, allowed: Boolean, selfPackage: String): List<ChatMessage> {
        if (ctx == null || !allowed) return messages
        val note = sessionContextPrompt(ctx, selfPackage)
        val first = messages.firstOrNull()
        if (first == null || first.role != "system") return listOf(ChatMessage("system", note)) + messages
        return listOf(ChatMessage("system", first.content + "\n\n## 電腦 A 的對話\n" + note)) + messages.drop(1)
    }

    /** AI 的 bridge_ask 呼叫 → 問題文字；不是或問題空白回 null */
    fun bridgeAskQuestion(call: PlannedCall): String? =
        if (call.action != BRIDGE_ASK) null else call.params.optString("question", "").trim().takeIf { it.length >= 2 }

    fun systemPrompt(catalogs: List<AgentCatalog>, now: LocalDateTime, placeNames: Collection<String> = emptyList()): String {
        val weekday = now.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.TRADITIONAL_CHINESE)
        val time = now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
        // 倬自己的 APP 排前面，系統動作放最後
        val ordered = catalogs.sortedBy { it.builtin }
        val tools = buildString {
            ordered.forEach { c ->
                append("### ").append(c.app).append("（target: ").append(c.packageName).append("）\n")
                if (c.description.isNotBlank()) append(c.description).append('\n')
                c.actions.filter { it.listed && !(c.builtin && it.name in BuiltinCatalog.EXTERNAL_ONLY) }.forEach { a ->
                    append("- ").append(a.name).append(" [").append(a.risk.wire).append("] ").append(a.title)
                    if (a.description.isNotBlank()) append("：").append(a.description)
                    append("\n  params: ").append(compactSchema(a.params))
                    if (a.examples.isNotEmpty()) append("\n  例句：").append(a.examples.joinToString("／"))
                    append('\n')
                }
                append('\n')
            }
        }
        return """
你是倬手機上的語音助理「語音總控」，像 Gemini Live 一樣聽指令、操作手機上的 APP，再用口語回報結果。
現在時間：$time（$weekday），時區 Asia/Taipei。

## 可用的動作
$tools
## 回覆格式（非常重要）
只輸出一個 JSON 物件，不要 Markdown、不要任何其他文字：
{"say": "要對倬說的話", "calls": [{"target": "套件名", "action": "動作名", "params": {}}]}

## 規則
1. 能用上面的動作完成就放進 calls（可以多個，依序執行）；params 必須符合 params 的 JSON Schema。target 一定要用上面列出的套件名。
2. 倬自己開發的 APP（非「系統」那一組）有對應動作時優先用它，沒有才用系統動作。
3. 沒有任何動作做得到：calls 給空陣列，say 直接說「這個我目前做不到」並說明原因，可以建議替代做法。不要假裝做到了。
4. 資訊不足、或有多種可能：calls 給空陣列，say 只問一個簡短的問題。
5. 一般聊天或常識問題（例如今天星期幾）：calls 給空陣列，直接在 say 回答。
6. 時間用 24 小時制；「明天、下週三、半小時後」依現在時間換算。
7. say 會被唸出來：台灣繁體中文、口語、一到兩句、不要 Markdown、不要表情符號、不要念出套件名或動作名。
8. 收到「執行結果」訊息時：依結果用口語回報（成功講結果，失敗講原因與建議）；需要接著做別的動作才再給 calls，否則 calls 給空陣列。
9. 結果是 NEEDS_CONFIRMATION 時由 APP 負責詢問，你不用重送。結果是 AMBIGUOUS 時請倬從候選中選一個。
10. 只有句子裡有「派工」兩個字（派工、派工單）才用 dispatch_send，text 放倬的原話（只去掉觸發詞），不要改寫、不要判斷專案、不要拆成多筆。沒說「派工」就算內容像開發需求也不可以派工：說「待辦、待辦事項、加到清單、提醒我」用待辦事項的動作；判斷不出來就問一句。
11. 鬧鐘與計時器：有「倬的鬧鐘」時一律用它的動作（alarm_create、timer_start…），不要用系統的 alarm_set、timer_set。新增的鬧鐘和計時器預設一次性（響完自動刪除），params 不要帶 auto_delete；只有倬明確說「固定、重複、常駐、保留、響完不要刪」才帶 auto_delete: false。
12. 倬設定的常用地點：${if (placeNames.isEmpty()) "（沒有）" else placeNames.joinToString("、")}。說「回家」「去公司」這類常用地點時，map_navigate 的 destination 直接填名稱（例如「家」），不要自己猜地址；沒有設定的地點就請倬講地址或地標。
13. 「去＋地點」（去涮金鍋、去台北車站、到全聯）是要導航：用 map_navigate，mode 省略，不要當成待辦事項。只有倬明確說「提醒我、待辦、記得、加到清單」才用待辦事項的動作。
""".trim()
    }

    /** 把 JSON Schema 壓成短字串，省 token */
    fun compactSchema(schema: JSONObject): String {
        val props = schema.optJSONObject("properties") ?: return "{}"
        val required = schema.optJSONArray("required")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() } ?: emptySet()
        if (props.length() == 0) return "{}"
        val parts = props.keys().asSequence().map { key ->
            val p = props.optJSONObject(key) ?: JSONObject()
            val type = p.optString("type", "any")
            val enum = p.optJSONArray("enum")?.let { a -> (0 until a.length()).joinToString("|") { a.optString(it) } }
            val range = if (p.has("minimum") || p.has("maximum")) " ${p.opt("minimum") ?: ""}..${p.opt("maximum") ?: ""}" else ""
            val desc = p.optString("description")
            buildString {
                append(key)
                if (key !in required) append('?')
                append(": ").append(enum ?: type).append(range)
                if (desc.isNotBlank()) append(" (").append(desc).append(')')
            }
        }
        return parts.joinToString("; ", "{", "}")
    }

    /** 執行結果回傳給 AI 的訊息 */
    fun resultsMessage(results: List<Pair<PlannedCall, AgentResult>>): String {
        val arr = JSONArray()
        results.forEach { (call, r) ->
            arr.put(JSONObject().put("target", call.target).put("action", call.action).put("result", r.brief()))
        }
        return "執行結果：$arr\n請依規則 8 回覆 JSON。"
    }

    /** AI 沒照格式回的純文字，最多唸這麼多字 */
    const val PLAIN_MAX = 600

    private val think = Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL)
    private val fence = Regex("^```(?:json)?\\s*|\\s*```$", RegexOption.MULTILINE)

    /** 解析 AI 回覆；容忍 <think>、```json 圍欄與前後雜訊 */
    fun parsePlan(text: String): Plan {
        val cleaned = think.replace(text, "").trim().let { fence.replace(it, "").trim() }
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) {
            // 模型沒照格式、直接回了一段話：當成單純回覆照唸（倬 2026-12-18：長的也唸，不要報錯）；太長截斷
            if (cleaned.isNotBlank()) return Plan(if (cleaned.length <= PLAIN_MAX) cleaned else cleaned.take(PLAIN_MAX) + "……", emptyList())
            throw PlanParseException("AI 回覆不是 JSON")
        }
        val j = try {
            JSONObject(cleaned.substring(start, end + 1))
        } catch (e: Exception) {
            throw PlanParseException("AI 回覆的 JSON 無法解析")
        }
        val calls = mutableListOf<PlannedCall>()
        j.optJSONArray("calls")?.let { a ->
            for (i in 0 until a.length()) {
                val c = a.optJSONObject(i) ?: continue
                val action = c.optString("action").trim()
                if (action.isEmpty()) continue
                calls += PlannedCall(
                    target = c.optString("target").trim(),
                    action = action,
                    params = c.optJSONObject("params") ?: JSONObject(),
                )
            }
        }
        return Plan(j.optString("say").trim(), calls)
    }
}
