package tw.hoonsor.voicehub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONObject
import tw.hoonsor.voicehub.Graph
import tw.hoonsor.voicehub.agent.ActionSpec
import tw.hoonsor.voicehub.agent.AgentCatalog
import tw.hoonsor.voicehub.agent.ParamOptions
import tw.hoonsor.voicehub.agent.Risk
import tw.hoonsor.voicehub.command.CommandRules
import tw.hoonsor.voicehub.command.CustomCommands
import tw.hoonsor.voicehub.ui.theme.C

/**
 * 選「哪個 APP → 哪個動作 → 參數」的共用元件：自訂語音指令與按鈕面板都用這個。
 * 「讀取資料」會向 APP 讀出動作清單與參數可選的值（見 agent.ParamOptions）。
 */

/** 選好的動作 */
data class ActionChoice(
    val target: String,
    val action: String,
    val params: JSONObject,
    val appLabel: String,
    val actionTitle: String,
    val risk: Risk?,
)

/** 編輯中的狀態（Compose state），用 [rememberActionPickerState] 建立 */
class ActionPickerState(target: String, action: String, params: JSONObject?) {
    var target by mutableStateOf(target)
    var action by mutableStateOf(action)
    val values = mutableStateMapOf<String, String>().apply { params?.let { p -> p.keys().forEach { put(it, p.opt(it).toString()) } } }
    val manual = mutableStateMapOf<String, Boolean>()
    var error by mutableStateOf("")

    fun usable(catalogs: List<AgentCatalog>) = catalogs.filter { cat -> cat.actions.any { it.listed } }
    fun catalog(catalogs: List<AgentCatalog>): AgentCatalog? {
        val u = usable(catalogs)
        return u.firstOrNull { it.packageName == target } ?: u.firstOrNull { it.action(action) != null }
    }

    /** 檢查必填與型別；成功回傳選好的動作，失敗把原因放進 error 回 null */
    fun build(catalogs: List<AgentCatalog>, excluded: Set<String> = emptySet()): ActionChoice? {
        val cat = catalog(catalogs)
        val spec = cat?.actions?.firstOrNull { it.name == action && it.listed && it.name !in excluded }
        if (cat == null || spec == null) { error = "請選 APP 和動作"; return null }
        val props = spec.params.optJSONObject("properties")
        val required = requiredOf(spec)
        val params = JSONObject()
        props?.keys()?.forEach { name ->
            val raw = values[name].orEmpty()
            if (raw.isBlank()) { if (name in required) { error = "「$name」是必填"; return null }; return@forEach }
            val type = props.optJSONObject(name)?.optString("type", "string") ?: "string"
            val v = CustomCommands.coerce(type, raw) ?: run { error = "「$name」格式不對（$type）"; return null }
            params.put(name, v)
        }
        error = ""
        return ActionChoice(cat.packageName, spec.name, params, appName(cat), spec.title, spec.risk)
    }
}

@Composable
fun rememberActionPickerState(target: String?, action: String?, params: JSONObject?, catalogs: List<AgentCatalog>): ActionPickerState =
    remember {
        ActionPickerState(
            target ?: catalogs.firstOrNull { it.builtin }?.packageName.orEmpty(),
            action.orEmpty(),
            params,
        )
    }

private fun requiredOf(spec: ActionSpec): List<String> =
    spec.params.optJSONArray("required")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()

internal fun riskLabel(r: Risk?): String = when (r) {
    Risk.READ -> "唯讀"
    Risk.REVERSIBLE -> "可復原"
    Risk.DESTRUCTIVE -> "要確認"
    null -> "找不到這個動作"
}

/** 正式版和 LAB 版都裝時名稱一樣，LAB 加註分辨 */
internal fun appName(cat: AgentCatalog): String =
    if (cat.builtin) "語音總控" else cat.app + if (cat.packageName.endsWith(".lab") && !cat.app.contains("LAB")) "（LAB）" else ""

internal fun paramsText(p: JSONObject): String = p.keys().asSequence().joinToString("，") { "$it=${p.opt(it)}" }

/** 讀取資料的結果（APP/清單動作/參數 → 選項），留在記憶體裡；APP 關掉再開要重新讀 */
internal val optionCache = mutableStateMapOf<String, List<ParamOptions.Option>>()

/**
 * 「讀取資料」：重新向各 APP 要動作清單（describe），再把這個 APP 各參數的清單動作（唯讀）各跑一次，
 * 結果放進 optionCache，參數就能用下拉選單選。回傳要顯示的說明。
 */
internal suspend fun loadOptions(pkg: String): String {
    Graph.registry.refresh()
    val c = Graph.registry.catalogs.value.firstOrNull { it.packageName == pkg } ?: return "找不到這個 APP 的動作，確認它有裝、版本夠新"
    val wanted = mutableMapOf<String, MutableList<Pair<String, ParamOptions.Source>>>()
    c.actions.filter { it.listed }.forEach { a ->
        val props = a.params.optJSONObject("properties") ?: return@forEach
        props.keys().forEach { n ->
            ParamOptions.sourceFor(c, a, n, props.optJSONObject(n) ?: JSONObject())?.let { src -> wanted.getOrPut(src.action) { mutableListOf() } += n to src }
        }
    }
    var got = 0
    val failed = mutableListOf<String>()
    wanted.forEach { (listAction, params) ->
        val r = Graph.registry.execute(c.packageName, listAction, JSONObject(), utterance = null)
        if (!r.ok) { failed += "${c.action(listAction)?.title ?: listAction}（${r.errorMessage}）"; return@forEach }
        params.forEach { (n, src) ->
            val o = ParamOptions.parse(r.data, n, src)
            optionCache["${c.packageName}/${src.action}/$n"] = o
            got += o.size
        }
    }
    return buildString {
        append("已讀取${appName(c)}：${c.actions.count { it.listed }} 個動作")
        if (wanted.isNotEmpty()) append("，${wanted.size} 份清單、共 $got 個可選的值") else append("（這個 APP 的參數沒有可讀的清單，要自己輸入）")
        if (failed.isNotEmpty()) append("；讀不到：${failed.joinToString("、")}")
    }
}

/**
 * 選 APP、讀取資料、選動作、填參數。
 * excluded：不列出的動作（指令模式用 CommandRules.NOT_IN_COMMAND_MODE）。停用與 external（只給其他 APP 呼叫）的動作一律不列。
 * destructiveNote：選到「要確認」的動作時顯示的提醒。
 */
@Composable
fun ActionPicker(
    state: ActionPickerState,
    catalogs: List<AgentCatalog>,
    excluded: Set<String> = CommandRules.NOT_IN_COMMAND_MODE,
    destructiveNote: String = "這個動作要確認：指令模式不會做，對話中說完會先問你。",
) {
    var loading by remember { mutableStateOf(false) }
    var loadNote by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val usable = state.usable(catalogs)
    val cat = state.catalog(catalogs)
    val actions = cat?.actions?.filter { it.listed && it.name !in excluded }.orEmpty()
    val spec: ActionSpec? = actions.firstOrNull { it.name == state.action }

    Column(Modifier.fillMaxWidth()) {
        Text("哪個 APP", color = C.muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp))
        if (usable.isEmpty()) Text("讀不到任何 APP 的動作，請按「讀取資料」。", color = C.warn, style = MaterialTheme.typography.bodyMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dropdown(usable.map { it.packageName to appName(it) }, cat?.packageName.orEmpty(), "選一個 APP", Modifier.weight(1f)) {
                if (it != state.target) { state.target = it; state.action = ""; state.values.clear(); loadNote = "" }
            }
            Spacer(Modifier.size(8.dp))
            OutlineButton(if (loading) "讀取中…" else "讀取資料", icon = Glyph.Refresh, enabled = !loading) {
                loading = true
                loadNote = ""
                scope.launch {
                    loadNote = runCatching { loadOptions(state.target) }.getOrElse { "讀取失敗：${it.message ?: it.javaClass.simpleName}" }
                    loading = false
                }
            }
        }
        if (loadNote.isNotBlank()) Text(loadNote, color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))

        if (cat != null) {
            Text("要做什麼（${actions.size} 個動作）", color = C.muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp))
            Dropdown(actions.map { it.name to "${it.title}（${riskLabel(it.risk)}）・${it.name}" }, state.action, "選一個動作", Modifier.fillMaxWidth()) {
                if (it != state.action) { state.action = it; state.values.clear() }
            }
        }

        if (spec != null && cat != null) {
            Text(spec.description, color = C.dim, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
            if (spec.risk == Risk.DESTRUCTIVE && destructiveNote.isNotBlank()) {
                Text(destructiveNote, color = C.warn, style = MaterialTheme.typography.bodyMedium)
            }
            val props = spec.params.optJSONObject("properties")
            val required = requiredOf(spec)
            props?.keys()?.asSequence()?.toList()?.forEach { name ->
                val p = props.optJSONObject(name) ?: JSONObject()
                val type = p.optString("type", "string")
                val label = "${p.optString("description").ifBlank { name }}（$name${if (name in required) "，必填" else "，可不填"}）"
                val enum = p.optJSONArray("enum")?.let { a -> (0 until a.length()).map { a.optString(it) } }
                val src = ParamOptions.sourceFor(cat, spec, name, p)
                val opts = src?.let { optionCache["${cat.packageName}/${it.action}/$name"] }
                val values = state.values
                Spacer(Modifier.height(8.dp))
                when {
                    enum != null && enum.isNotEmpty() -> {
                        Text(label, color = C.muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(bottom = 6.dp))
                        Dropdown(listOf("" to "（不填）") + enum.map { it to it }, values[name].orEmpty(), "選一個", Modifier.fillMaxWidth()) { values[name] = it; state.error = "" }
                    }
                    type == "boolean" -> ToggleRow(label, "", values[name] == "true") { values[name] = it.toString(); state.error = "" }
                    opts != null && opts.isNotEmpty() && state.manual[name] != true -> {
                        Text(label, color = C.muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(bottom = 6.dp))
                        val items = listOf("" to "（不填）") + opts.map { it.value.toString() to it.label }
                        Dropdown(items, values[name].orEmpty(), "選一個（共 ${opts.size} 個）", Modifier.fillMaxWidth()) { values[name] = it; state.error = "" }
                        Text("改成自己輸入", color = C.accent, style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 4.dp).clickable { state.manual[name] = true })
                    }
                    else -> {
                        Field(label, values[name].orEmpty(), { values[name] = it; state.error = "" })
                        when {
                            src != null && opts == null -> Text("可以按上面的「讀取資料」，從${appName(cat)}讀出可選的值（${src.action}）", color = C.dim, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                            src != null && opts != null && opts.isEmpty() -> Text("${appName(cat)}目前沒有可選的值，請自己輸入", color = C.dim, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                            opts != null && state.manual[name] == true -> Text("改回從清單選", color = C.accent, style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(top = 4.dp).clickable { state.manual[name] = false })
                        }
                    }
                }
            }
        }
    }
}

/** 下拉式選單：點了展開，選項多時可以捲動 */
@Composable
internal fun Dropdown(items: List<Pair<String, String>>, selected: String, hint: String, modifier: Modifier, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val label = items.firstOrNull { it.first == selected && selected.isNotEmpty() }?.second ?: selected.ifEmpty { hint }
    Box(modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(C.field)
                .border(1.dp, C.borderHi, RoundedCornerShape(12.dp))
                .clickable { open = true }
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, color = if (selected.isEmpty()) C.dim else C.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text("▾", color = C.muted, style = MaterialTheme.typography.bodyLarge)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.heightIn(max = 420.dp)) {
            items.forEach { (key, text) ->
                DropdownMenuItem(
                    text = { Text(text, color = if (key == selected) C.accent else C.text) },
                    onClick = { open = false; onSelect(key) },
                )
            }
        }
    }
}
