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
    val picker = rememberActionPickerState(original?.target, original?.action, original?.params, catalogs)

    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(if (original == null) "新增自訂指令" else "編輯自訂指令", color = C.text, style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(6.dp))
        Field("說法（好幾個用「、」分開）", phrases, { phrases = it; picker.error = "" }, placeholder = "例如：上班模式、我要上班了")
        ActionPicker(picker, catalogs)

        if (picker.error.isNotBlank()) Text(picker.error, color = C.danger, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
            OutlineButton("存檔", icon = Glyph.Check, primary = true) {
                val ps = CustomCommands.splitPhrases(phrases)
                val dup = CustomCommands.duplicates(ps, list, original?.id)
                picker.error = when {
                    ps.isEmpty() -> "請至少填一個說法"
                    ps.any { CustomCommands.phraseTooShort(it) } -> "說法太短，至少 2 個字"
                    dup.isNotEmpty() -> "這些說法別的自訂指令已經用了：${dup.joinToString("、")}"
                    else -> ""
                }
                if (picker.error.isEmpty()) {
                    val choice = picker.build(catalogs, CommandRules.NOT_IN_COMMAND_MODE) ?: return@OutlineButton
                    onSave(
                        CustomCommand(
                            id = original?.id ?: java.util.UUID.randomUUID().toString(),
                            phrases = ps, target = choice.target, action = choice.action, params = choice.params,
                            enabled = original?.enabled ?: true, appLabel = choice.appLabel, actionTitle = choice.actionTitle,
                        ),
                    )
                }
            }
            OutlineButton("取消", onClick = onCancel)
        }
    }
}
