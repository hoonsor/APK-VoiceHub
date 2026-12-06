package tw.hoonsor.voicehub.agent

import org.json.JSONArray
import org.json.JSONObject

/**
 * 自訂語音指令設定頁的「讀取資料」：替動作的參數找可以選的值（倬 2026-12-06：腳本名稱不要自己打字）。
 *
 * 選項從哪裡來（先找到的為準）：
 * 1. 參數宣告了 `x-options`（協定第 3 節，選填）：`{"action":"script_list","items":"scripts","value":"name","label":"name"}`
 * 2. 命名慣例（APP 不用改版）：同一個 APP 裡、沒有必填參數的唯讀動作
 *    - `<參數名>_list`（album → album_list、list → list_list）
 *    - 參數是 name／title／id 時，用 `<動作的物件>_list`（script_run → script_list、todo_complete → todo_list）
 * 讀到的結果取 data 裡第一個陣列，元素是字串或物件；物件依序取參數同名欄位、name、title、id 當值。
 * 純邏輯，JVM 測試見 ParamOptionsTest。
 */
object ParamOptions {
    data class Source(val action: String, val items: String? = null, val value: String? = null, val label: String? = null)
    data class Option(val value: Any, val label: String)

    private val idLike = setOf("name", "title", "id")
    private val creating = setOf("add", "create", "new", "rename", "record", "save", "remember", "draft", "duplicate", "draft")

    fun sourceFor(catalog: AgentCatalog, action: ActionSpec, param: String, prop: JSONObject): Source? {
        prop.optJSONObject("x-options")?.let { x ->
            val a = x.optString("action")
            if (a.isNotBlank()) return Source(a, x.optString("items").ifBlank { null }, x.optString("value").ifBlank { null }, x.optString("label").ifBlank { null })
        }
        if (prop.has("enum") || prop.optString("type") == "boolean") return null
        fun usable(name: String): Boolean {
            val a = catalog.action(name) ?: return false
            if (a.name == action.name || a.risk != Risk.READ || a.deprecated) return false
            val req = a.params.optJSONArray("required")
            return req == null || req.length() == 0
        }
        val base = param.removeSuffix("_id").removeSuffix("Id")
        "${base}_list".takeIf { base != param || param !in idLike }?.let { if (usable(it)) return Source(it) }
        val obj = action.name.substringBeforeLast('_', "")
        val verb = action.name.substringAfterLast('_')
        // 新增、改名這類動作的 name／title 是「新的值」，不能從現有清單選（todo_add 的 title、album_rename 的 name）
        if (verb in creating && param != "${obj}_id" && param != "id") return null
        if (obj.isNotEmpty() && (param in idLike || param == "${obj}_id")) {
            "${obj}_list".let { if (usable(it)) return Source(it) }
        }
        return null
    }

    /** 從清單動作的 data 取出選項；找不到陣列回空清單 */
    fun parse(data: JSONObject?, param: String, src: Source): List<Option> {
        if (data == null) return emptyList()
        val arr: JSONArray = src.items?.let { data.optJSONArray(it) }
            ?: data.keys().asSequence().mapNotNull { data.optJSONArray(it) }.firstOrNull()
            ?: return emptyList()
        val out = mutableListOf<Option>()
        for (i in 0 until arr.length()) {
            when (val e = arr.opt(i)) {
                is String -> if (e.isNotBlank()) out += Option(e, e)
                is JSONObject -> {
                    val vKey = src.value ?: listOf(param, "name", "title", "id").firstOrNull { e.has(it) && !e.isNull(it) } ?: continue
                    val v = e.opt(vKey) ?: continue
                    if (v == JSONObject.NULL) continue
                    val name = (src.label?.let { e.optString(it) } ?: listOf("name", "title").map { e.optString(it) }.firstOrNull { it.isNotBlank() })
                        .orEmpty().ifBlank { v.toString() }
                    out += Option(v, if (vKey == "id" && name != v.toString()) "$name（$v）" else name)
                }
            }
        }
        return out.distinctBy { it.value.toString() }
    }
}
