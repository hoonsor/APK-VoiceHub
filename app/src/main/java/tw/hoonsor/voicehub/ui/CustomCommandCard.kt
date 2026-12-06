package tw.hoonsor.voicehub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONObject
import tw.hoonsor.voicehub.Graph
import tw.hoonsor.voicehub.agent.ActionSpec
import tw.hoonsor.voicehub.agent.AgentApi
import tw.hoonsor.voicehub.agent.AgentCatalog
import tw.hoonsor.voicehub.agent.ParamOptions
import tw.hoonsor.voicehub.agent.Risk
import tw.hoonsor.voicehub.command.CommandRules
import tw.hoonsor.voicehub.command.CustomCommand
import tw.hoonsor.voicehub.command.CustomCommands
import tw.hoonsor.voicehub.ui.theme.C

/**
 * 設定 › 自訂語音指令：自己定說法，綁到任何一個 APP 開放的動作。
 * 對話中和指令模式都會先比對這裡（說法要完全一樣）；指令模式只做唯讀、可復原的動作。
 * 存檔立刻生效，不用按最下面的「儲存」。
 */
@Composable
fun CustomCommandCard() {
    val s = Graph.settings
    var list by remember { mutableStateOf(CustomCommands.parse(s.customCommands)) }
    var editing by remember { mutableStateOf<CustomCommand?>(null) }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<CustomCommand?>(null) }
    var result by remember { mutableStateOf("" to (null as Boolean?)) }
    val scope = rememberCoroutineScope()
    val catalogs by Graph.registry.catalogs.collectAsState()
    LaunchedEffect(Unit) { runCatching { Graph.registry.refresh() } }

    fun save(newList: List<CustomCommand>) {
        list = newList
        s.customCommands = CustomCommands.serialize(newList)
    }

    Card {
        Text(
            "自己定一句話，綁到語音總控或其他自建 APP 的動作。在對話裡或指令模式中說出一模一樣的話就直接執行，不問 AI。" +
                "開頭的「幫我／請」和結尾的「一下／吧」可以省略。",
            color = C.muted, style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            "指令模式只做「唯讀」「可復原」的動作；標「要確認」的動作只能在對話中用，說完會先問你。",
            color = C.dim, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp),
        )
        Spacer(Modifier.height(8.dp))
        if (list.isEmpty() && !adding) {
            Text("還沒有自訂指令。", color = C.dim, style = MaterialTheme.typography.bodyMedium)
        }
        list.forEach { c ->
            if (editing?.id == c.id) {
                CommandEditor(c, list, catalogs, onCancel = { editing = null }) { updated ->
                    save(list.map { if (it.id == c.id) updated else it }); editing = null
                }
            } else {
                CommandRow(
                    c, catalogs,
                    onToggle = { on -> save(list.map { if (it.id == c.id) it.copy(enabled = on) else it }) },
                    onEdit = { editing = c; adding = false },
                    onDelete = { deleting = c },
                    onTest = {
                        result = "執行中…" to null
                        scope.launch {
                            val r = runCatching { Graph.registry.execute(c.target, c.action, JSONObject(c.params.toString()), utterance = c.phrases.firstOrNull()) }
                                .getOrElse { tw.hoonsor.voicehub.agent.AgentResult.fail(AgentApi.INTERNAL, it.message ?: it.javaClass.simpleName) }
                            result = when {
                                r.ok -> "「${c.phrases.firstOrNull()}」→ ${r.summary.ifBlank { "完成" }}" to true
                                r.errorCode == AgentApi.NEEDS_CONFIRMATION -> "這個動作要確認，請在對話中說「${c.phrases.firstOrNull()}」試試" to null
                                else -> "失敗：${r.errorMessage}" to false
                            }
                        }
                    },
                )
            }
        }
        ResultText(result.first, result.second)
        if (adding) {
            CommandEditor(null, list, catalogs, onCancel = { adding = false }) { created ->
                save(list + created); adding = false
            }
        } else if (editing == null) {
            Spacer(Modifier.height(8.dp))
            OutlineButton("新增自訂指令", icon = Glyph.Mic) { adding = true; result = "" to null }
        }
    }

    deleting?.let { c ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("刪除自訂指令") },
            text = { Text("要刪除「${c.phrases.joinToString("、")}」嗎？") },
            confirmButton = { TextButton({ save(list.filter { it.id != c.id }); deleting = null }) { Text("刪除") } },
            dismissButton = { TextButton({ deleting = null }) { Text("取消") } },
        )
    }
}

private fun riskLabel(r: Risk?): String = when (r) {
    Risk.READ -> "唯讀"
    Risk.REVERSIBLE -> "可復原"
    Risk.DESTRUCTIVE -> "要確認"
    null -> "找不到這個動作"
}

/** 正式版和 LAB 版都裝時名稱一樣，LAB 加註分辨 */
private fun appName(cat: AgentCatalog): String = if (cat.builtin) "語音總控" else cat.app + if (cat.packageName.endsWith(".lab") && !cat.app.contains("LAB")) "（LAB）" else ""

@Composable
private fun CommandRow(
    c: CustomCommand,
    catalogs: List<AgentCatalog>,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onTest: () -> Unit,
) {
    val risk = Graph.registry.riskOf(c.target, c.action)
    val missing = catalogs.size > 1 && Graph.registry.resolve(c.target, c.action) == null
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("「${c.phrases.joinToString("」「")}」", color = C.text, style = MaterialTheme.typography.bodyLarge)
                Text(
                    "→ ${c.appLabel.ifBlank { c.target }}・${c.actionTitle.ifBlank { c.action }}" +
                        (if (c.params.length() > 0) "（${paramsText(c.params)}）" else "") + "　${riskLabel(risk)}",
                    color = if (missing) C.warn else C.muted, style = MaterialTheme.typography.bodyMedium,
                )
                if (missing) Text("找不到這個動作：APP 沒裝、沒開放或改版了", color = C.warn, style = MaterialTheme.typography.bodyMedium)
            }
            Switch(checked = c.enabled, onCheckedChange = onToggle)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
            OutlineButton("試一次", icon = Glyph.Play, onClick = onTest)
            OutlineButton("編輯", onClick = onEdit)
            OutlineButton("刪除", icon = Glyph.Cross, onClick = onDelete)
        }
    }
}

private fun paramsText(p: JSONObject): String = p.keys().asSequence().joinToString("，") { "$it=${p.opt(it)}" }

/** 新增或編輯一筆：說法 → 選 APP → 選動作 → 填參數 */
@Composable
private fun CommandEditor(
    original: CustomCommand?,
    list: List<CustomCommand>,
    catalogs: List<AgentCatalog>,
    onCancel: () -> Unit,
    onSave: (CustomCommand) -> Unit,
) {
    var phrases by remember { mutableStateOf(original?.phrases?.joinToString("、").orEmpty()) }
    val usable = catalogs.filter { cat -> cat.actions.any { !it.deprecated } }
    var target by remember { mutableStateOf(original?.target ?: usable.firstOrNull { it.builtin }?.packageName.orEmpty()) }
    var action by remember { mutableStateOf(original?.action.orEmpty()) }
    val values = remember { mutableStateMapOf<String, String>().apply { original?.params?.let { p -> p.keys().forEach { put(it, p.opt(it).toString()) } } } }
    var error by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var loadNote by remember { mutableStateOf("") }
    val manual = remember { mutableStateMapOf<String, Boolean>() }
    val scope = rememberCoroutineScope()

    val cat = usable.firstOrNull { it.packageName == target } ?: usable.firstOrNull { it.action(action) != null }
    val actions = cat?.actions?.filter { !it.deprecated && it.name !in CommandRules.NOT_IN_COMMAND_MODE }.orEmpty()
    val spec: ActionSpec? = actions.firstOrNull { it.name == action }

    /**
     * 「讀取資料」：重新向各 APP 要動作清單（describe），再把這個 APP 各參數的清單動作（唯讀）各跑一次，
     * 結果放進 optionCache，參數就能用下拉選單選。回傳要顯示的說明。
     */
    suspend fun loadOptions(pkg: String): String {
        Graph.registry.refresh()
        val c = Graph.registry.catalogs.value.firstOrNull { it.packageName == pkg } ?: return "找不到這個 APP 的動作，確認它有裝、版本夠新"
        val wanted = mutableMapOf<String, MutableList<Pair<String, ParamOptions.Source>>>()
        c.actions.filter { !it.deprecated }.forEach { a ->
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
            append("已讀取${appName(c)}：${c.actions.count { !it.deprecated }} 個動作")
            if (wanted.isNotEmpty()) append("，${wanted.size} 份清單、共 $got 個可選的值") else append("（這個 APP 的參數沒有可讀的清單，要自己輸入）")
            if (failed.isNotEmpty()) append("；讀不到：${failed.joinToString("、")}")
        }
    }

    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(if (original == null) "新增自訂指令" else "編輯自訂指令", color = C.text, style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(6.dp))
        Field("說法（好幾個用「、」分開）", phrases, { phrases = it; error = "" }, placeholder = "例如：上班模式、我要上班了")

        Text("哪個 APP", color = C.muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp))
        if (usable.isEmpty()) Text("讀不到任何 APP 的動作，請按「讀取資料」。", color = C.warn, style = MaterialTheme.typography.bodyMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dropdown(
                usable.map { it.packageName to appName(it) }, cat?.packageName.orEmpty(), "選一個 APP", Modifier.weight(1f),
            ) { if (it != target) { target = it; action = ""; values.clear(); loadNote = "" } }
            Spacer(Modifier.size(8.dp))
            OutlineButton(if (loading) "讀取中…" else "讀取資料", icon = Glyph.Refresh, enabled = !loading) {
                loading = true
                loadNote = ""
                scope.launch {
                    loadNote = runCatching { loadOptions(target) }.getOrElse { "讀取失敗：${it.message ?: it.javaClass.simpleName}" }
                    loading = false
                }
            }
        }
        if (loadNote.isNotBlank()) Text(loadNote, color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))

        if (cat != null) {
            Text("要做什麼（${actions.size} 個動作）", color = C.muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp))
            Dropdown(actions.map { it.name to "${it.title}（${riskLabel(it.risk)}）・${it.name}" }, action, "選一個動作", Modifier.fillMaxWidth()) {
                if (it != action) { action = it; values.clear() }
            }
        }

        if (spec != null && cat != null) {
            Text(spec.description, color = C.dim, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
            if (spec.risk == Risk.DESTRUCTIVE) {
                Text("這個動作要確認：指令模式不會做，對話中說完會先問你。", color = C.warn, style = MaterialTheme.typography.bodyMedium)
            }
            val props = spec.params.optJSONObject("properties")
            val required = spec.params.optJSONArray("required")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            props?.keys()?.asSequence()?.toList()?.forEach { name ->
                val p = props.optJSONObject(name) ?: JSONObject()
                val type = p.optString("type", "string")
                val label = "${p.optString("description").ifBlank { name }}（$name${if (name in required) "，必填" else "，可不填"}）"
                val enum = p.optJSONArray("enum")?.let { a -> (0 until a.length()).map { a.optString(it) } }
                val src = ParamOptions.sourceFor(cat, spec, name, p)
                val opts = src?.let { optionCache["${cat.packageName}/${it.action}/$name"] }
                Spacer(Modifier.height(8.dp))
                when {
                    enum != null && enum.isNotEmpty() -> {
                        Text(label, color = C.muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(bottom = 6.dp))
                        Dropdown(listOf("" to "（不填）") + enum.map { it to it }, values[name].orEmpty(), "選一個", Modifier.fillMaxWidth()) { values[name] = it; error = "" }
                    }
                    type == "boolean" -> ToggleRow(label, "", values[name] == "true") { values[name] = it.toString(); error = "" }
                    opts != null && opts.isNotEmpty() && manual[name] != true -> {
                        Text(label, color = C.muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(bottom = 6.dp))
                        val items = listOf("" to "（不填）") + opts.map { it.value.toString() to it.label }
                        Dropdown(items, values[name].orEmpty(), "選一個（共 ${opts.size} 個）", Modifier.fillMaxWidth()) { values[name] = it; error = "" }
                        Text("改成自己輸入", color = C.accent, style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 4.dp).clickable { manual[name] = true })
                    }
                    else -> {
                        Field(label, values[name].orEmpty(), { values[name] = it; error = "" })
                        when {
                            src != null && opts == null -> Text("可以按上面的「讀取資料」，從${appName(cat)}讀出可選的值（${src.action}）", color = C.dim, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                            src != null && opts != null && opts.isEmpty() -> Text("${appName(cat)}目前沒有可選的值，請自己輸入", color = C.dim, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                            opts != null && manual[name] == true -> Text("改回從清單選", color = C.accent, style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(top = 4.dp).clickable { manual[name] = false })
                        }
                    }
                }
            }
        }

        if (error.isNotBlank()) Text(error, color = C.danger, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
            OutlineButton("存檔", icon = Glyph.Check, primary = true) {
                val ps = CustomCommands.splitPhrases(phrases)
                val props = spec?.params?.optJSONObject("properties")
                val required = spec?.params?.optJSONArray("required")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
                val params = JSONObject()
                var bad: String? = null
                props?.keys()?.forEach { name ->
                    val raw = values[name].orEmpty()
                    if (raw.isBlank()) { if (name in required) bad = "「$name」是必填"; return@forEach }
                    val v = CustomCommands.coerce(props.optJSONObject(name)?.optString("type", "string") ?: "string", raw)
                    if (v == null) bad = "「$name」格式不對（${props.optJSONObject(name)?.optString("type")}）" else params.put(name, v)
                }
                val dup = CustomCommands.duplicates(ps, list, original?.id)
                error = when {
                    ps.isEmpty() -> "請至少填一個說法"
                    ps.any { CustomCommands.phraseTooShort(it) } -> "說法太短，至少 2 個字"
                    dup.isNotEmpty() -> "這些說法別的自訂指令已經用了：${dup.joinToString("、")}"
                    cat == null || spec == null -> "請選 APP 和動作"
                    bad != null -> bad!!
                    else -> ""
                }
                if (error.isEmpty()) {
                    onSave(
                        CustomCommand(
                            id = original?.id ?: java.util.UUID.randomUUID().toString(),
                            phrases = ps, target = cat!!.packageName, action = spec!!.name, params = params,
                            enabled = original?.enabled ?: true, appLabel = appName(cat), actionTitle = spec.title,
                        ),
                    )
                }
            }
            OutlineButton("取消", onClick = onCancel)
        }
    }
}

/** 讀取資料的結果（APP/清單動作/參數 → 選項），留在記憶體裡；設定頁關掉再開要重新讀 */
private val optionCache = androidx.compose.runtime.mutableStateMapOf<String, List<ParamOptions.Option>>()

/** 下拉式選單：點了展開，選項多時可以捲動 */
@Composable
private fun Dropdown(items: List<Pair<String, String>>, selected: String, hint: String, modifier: Modifier, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val label = items.firstOrNull { it.first == selected && selected.isNotEmpty() }?.second ?: selected.ifEmpty { hint }
    androidx.compose.foundation.layout.Box(modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                .background(C.field)
                .border(1.dp, C.borderHi, androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                .clickable { open = true }
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, color = if (selected.isEmpty()) C.dim else C.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text("▾", color = C.muted, style = MaterialTheme.typography.bodyLarge)
        }
        androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.heightIn(max = 420.dp)) {
            items.forEach { (key, text) ->
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(text, color = if (key == selected) C.accent else C.text) },
                    onClick = { open = false; onSelect(key) },
                )
            }
        }
    }
}
