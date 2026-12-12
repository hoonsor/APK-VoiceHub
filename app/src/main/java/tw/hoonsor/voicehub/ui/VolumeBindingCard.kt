package tw.hoonsor.voicehub.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import tw.hoonsor.voicehub.Graph
import tw.hoonsor.voicehub.agent.AgentCatalog
import tw.hoonsor.voicehub.agent.Risk
import tw.hoonsor.voicehub.assistant.VolumeAccessibilityService
import tw.hoonsor.voicehub.assistant.VolumeGestureService
import tw.hoonsor.voicehub.assistant.VolumeShortcutRunner
import tw.hoonsor.voicehub.ui.theme.C
import tw.hoonsor.voicehub.voice.VolumeBinding
import tw.hoonsor.voicehub.voice.VolumeBindings
import tw.hoonsor.voicehub.voice.VolumePattern
import tw.hoonsor.voicehub.voice.VolumePatterns
import tw.hoonsor.voicehub.voice.VolumeSpeed
import tw.hoonsor.voicehub.voice.VolumeGestureDispatcher

/**
 * 設定 › 音量鍵快捷動作：某個按法直接執行某個 APP 的動作（不叫出對話畫面、不唸）。
 * 例：「加、加、減、減」→ 靈感筆記 快速訪談錄音。按法不能跟「叫出語音總控」或其他組重複。
 * 存檔立刻生效，不用按最下面的「儲存」；存在設定 volumeBindings，跟設定一起備份。
 */
@Composable
fun VolumeBindingCard() {
    val ctx = LocalContext.current
    val s = Graph.settings
    var list by remember { mutableStateOf(VolumeBindings.parse(s.volumeBindings)) }
    var editing by remember { mutableStateOf<VolumeBinding?>(null) }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<VolumeBinding?>(null) }
    var result by remember { mutableStateOf("" to (null as Boolean?)) }
    val scope = rememberCoroutineScope()
    val catalogs by Graph.registry.catalogs.collectAsState()
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) { runCatching { Graph.registry.refresh() } }

    fun save(newList: List<VolumeBinding>) {
        list = newList
        s.volumeBindings = VolumeBindings.serialize(newList)
        if (newList.any { it.enabled } && Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        // 待命服務與無障礙服務重讀按法（沒開叫出、也沒有開著的快捷動作時會停掉待命）
        VolumeGestureService.sync(ctx)
    }

    Card {
        Text(
            "按某個音量鍵按法，直接執行語音總控或其他自建 APP 的動作，不叫出對話畫面。例如「加、加、減、減」開始或停止靈感筆記的快速訪談錄音。",
            color = C.muted, style = MaterialTheme.typography.bodyMedium,
        )
        HelpText(
            "按完音量會調回原本的值；螢幕關著、鎖定中、聽音樂時都有效（鎖定時不受「音量鍵叫出」裡「螢幕鎖定時」的設定限制）。" +
                "成功時不會出聲，由那個 APP 自己回饋（例如震動）；失敗時發一則通知寫出原因。標「要確認」的動作不能綁。" +
                "建議打開上面的無障礙服務：螢幕關著時要開畫面才不會被系統擋下。按的速度跟上面的設定一樣，4 下的按法時間自動放寬。",
            Modifier.padding(top = 4.dp),
        )
        if (list.any { it.enabled } && !VolumeAccessibilityService.isEnabledInSettings(ctx)) {
            Text("無障礙服務未開啟：螢幕關著時可能偵測不到，或開不了畫面（會改發通知讓你點）。", color = C.warn, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
        }
        Spacer(Modifier.height(8.dp))
        if (list.isEmpty() && !adding) {
            Text("還沒有快捷動作。", color = C.dim, style = MaterialTheme.typography.bodyMedium)
        }
        list.forEach { b ->
            if (editing?.id == b.id) {
                BindingEditor(b, list, catalogs, onCancel = { editing = null }) { updated ->
                    save(list.map { if (it.id == b.id) updated else it }); editing = null
                }
            } else {
                BindingRow(
                    b, catalogs,
                    onToggle = { on -> save(list.map { if (it.id == b.id) it.copy(enabled = on) else it }) },
                    onEdit = { editing = b; adding = false; result = "" to null },
                    onDelete = { deleting = b },
                    onTest = {
                        result = "執行中…" to null
                        scope.launch {
                            val outcome = runCatching { VolumeShortcutRunner.run(ctx, b, "[測試] ${VolumePatterns.short(b.pattern)}") }
                                .getOrElse { "失敗：${it.message ?: it.javaClass.simpleName}" }
                            result = "${b.displayName} → $outcome" to !outcome.startsWith("失敗")
                        }
                    },
                )
            }
        }
        ResultText(result.first, result.second)
        if (adding) {
            BindingEditor(null, list, catalogs, onCancel = { adding = false }) { created ->
                save(list + created); adding = false
            }
        } else if (editing == null) {
            Spacer(Modifier.height(8.dp))
            OutlineButton("新增快捷動作", icon = Glyph.Bolt) { adding = true; result = "" to null }
        }
    }

    deleting?.let { b ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("刪除快捷動作") },
            text = { Text("要刪除「${VolumePatterns.label(b.pattern)}」→「${b.displayName}」嗎？") },
            confirmButton = { TextButton({ save(list.filter { it.id != b.id }); deleting = null }) { Text("刪除") } },
            dismissButton = { TextButton({ deleting = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun BindingRow(
    b: VolumeBinding,
    catalogs: List<AgentCatalog>,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onTest: () -> Unit,
) {
    val missing = catalogs.size > 1 && Graph.registry.resolve(b.target, b.action) == null
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("「${VolumePatterns.label(b.pattern)}」", color = C.text, style = MaterialTheme.typography.bodyLarge)
                Text(
                    "→ ${b.appLabel.ifBlank { b.target }}・${b.actionTitle.ifBlank { b.action }}" +
                        (if (b.params.length() > 0) "（${paramsText(b.params)}）" else ""),
                    color = if (missing) C.warn else C.muted, style = MaterialTheme.typography.bodyMedium,
                )
                if (missing) Text("找不到這個動作：APP 沒裝、沒開放或改版了", color = C.warn, style = MaterialTheme.typography.bodyMedium)
            }
            Switch(checked = b.enabled, onCheckedChange = onToggle)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
            OutlineButton("測試", icon = Glyph.Play, onClick = onTest)
            OutlineButton("編輯", onClick = onEdit)
            OutlineButton("刪除", icon = Glyph.Cross, onClick = onDelete)
        }
    }
}

private const val CUSTOM = "__custom__"

/** 自訂按法：按「加」「減」依序加入，「退一格」「清除」修改；3～6 下 */
@Composable
private fun CustomPatternBuilder(steps: List<Int>, onChange: (List<Int>) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(
            if (steps.isEmpty()) "依序按「加」「減」組出按法（${VolumePatterns.MIN_STEPS}～${VolumePatterns.MAX_STEPS} 下）"
            else "按法：${VolumePatterns.stepsLabel(steps)}（${steps.size} 下）",
            color = if (steps.size in VolumePatterns.MIN_STEPS..VolumePatterns.MAX_STEPS) C.text else C.muted,
            style = MaterialTheme.typography.bodyLarge,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            val full = steps.size >= VolumePatterns.MAX_STEPS
            OutlineButton("加", enabled = !full) { onChange(steps + 1) }
            OutlineButton("減", enabled = !full) { onChange(steps + -1) }
            OutlineButton("退一格", enabled = steps.isNotEmpty()) { onChange(steps.dropLast(1)) }
            OutlineButton("清除", enabled = steps.isNotEmpty()) { onChange(emptyList()) }
        }
        if (steps.isNotEmpty() && steps.size < VolumePatterns.MIN_STEPS) {
            Text("至少要 ${VolumePatterns.MIN_STEPS} 下，太短容易平常調音量就誤觸", color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

/** 新增或編輯一組：按法 → 選 APP → 選動作（→ 參數） */
@Composable
private fun BindingEditor(
    original: VolumeBinding?,
    list: List<VolumeBinding>,
    catalogs: List<AgentCatalog>,
    onCancel: () -> Unit,
    onSave: (VolumeBinding) -> Unit,
) {
    val s = Graph.settings
    // 開著「叫出語音總控」時它的按法不能用；關著時也擋，免得之後打開撞在一起
    val assistantPattern = s.volumePattern
    var pattern by remember {
        mutableStateOf(original?.pattern ?: VolumeBindings.defaultPattern(assistantPattern, list)?.name.orEmpty())
    }
    // 新增時，目錄裡找得到靈感筆記的快速訪談錄音就預設選它
    val defaultTarget = remember {
        if (original != null) null
        else VolumeBindings.defaultTarget(catalogs.filter { c -> c.action(VolumeBindings.IDEANOTE_QUICK)?.deprecated == false }.map { it.packageName })
    }
    val picker = rememberActionPickerState(
        original?.target ?: defaultTarget,
        original?.action ?: defaultTarget?.let { VolumeBindings.IDEANOTE_QUICK },
        original?.params,
        catalogs,
    )

    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(if (original == null) "新增快捷動作" else "編輯快捷動作", color = C.text, style = MaterialTheme.typography.titleSmall)
        Text("按法", color = C.muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp, bottom = 6.dp))
        val items = VolumePattern.entries.map { p ->
            val why = VolumeBindings.conflict(p.name, assistantPattern, list, original?.id)
            p.name to (p.label + if (why != null) "（已使用）" else "")
        } + (CUSTOM to "自訂…")
        // 自訂按法（倬 2026-12-12）：用「加」「減」組出 3～6 下
        var custom by remember { mutableStateOf(VolumePatterns.stepsOf(original?.pattern)?.takeIf { VolumePatterns.isCustom(original?.pattern) } ?: emptyList()) }
        var customOn by remember { mutableStateOf(VolumePatterns.isCustom(original?.pattern)) }
        ChipRow(items, if (customOn) CUSTOM else pattern) {
            picker.error = ""
            if (it == CUSTOM) {
                customOn = true
                pattern = if (custom.size >= VolumePatterns.MIN_STEPS) VolumePatterns.keyOf(custom) else ""
            } else {
                customOn = false
                pattern = it
            }
        }
        if (customOn) {
            CustomPatternBuilder(custom) { steps ->
                custom = steps
                picker.error = ""
                pattern = if (steps.size >= VolumePatterns.MIN_STEPS) VolumePatterns.keyOf(steps) else "SEQ:"
            }
        }
        // 跟其他按法的關係：重複就提示；是別組的開頭（或別組是它的開頭）就說明會多等一下
        if (pattern.isNotBlank() && VolumePatterns.stepsOf(pattern) != null) {
            val others = buildList {
                if (s.volumeGesture) add(assistantPattern)
                list.filter { it.id != original?.id }.forEach { add(it.pattern) }
            }
            val why = VolumeBindings.conflict(pattern, assistantPattern, list, original?.id)
            val settle = VolumeGestureDispatcher.settleFor(VolumeSpeed.of(s.volumeSpeed).gapMs) / 1000.0
            val longer = VolumePatterns.extendedBy(pattern, others)
            val shorter = others.filter { pattern in VolumePatterns.extendedBy(it, listOf(pattern)) }
            val note = buildList {
                if (why != null) add(why)
                if (longer.isNotEmpty()) add("「${VolumePatterns.label(pattern)}」是「${longer.joinToString("」「") { VolumePatterns.label(it) }}」的開頭：按完要等 $settle 秒沒再按才執行")
                if (shorter.isNotEmpty()) add("「${shorter.joinToString("」「") { VolumePatterns.label(it) }}」是這個按法的開頭：按那一組時會等 $settle 秒確認你沒有接著按")
            }
            if (note.isNotEmpty()) Text(note.joinToString("\n"), color = if (why != null) C.danger else C.warn, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
        }
        ActionPicker(
            picker, catalogs,
            excluded = VolumeBindings.EXCLUDED_ACTIONS,
            destructiveNote = "這個動作要確認：音量鍵快捷動作沒辦法確認，不能綁。",
        )

        if (picker.error.isNotBlank()) Text(picker.error, color = C.danger, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
            OutlineButton("存檔", icon = Glyph.Check, primary = true) {
                VolumeBindings.conflict(pattern, assistantPattern, list, original?.id)?.let { picker.error = it; return@OutlineButton }
                val choice = picker.build(catalogs, VolumeBindings.EXCLUDED_ACTIONS) ?: return@OutlineButton
                if (choice.risk == Risk.DESTRUCTIVE) {
                    picker.error = "「${choice.actionTitle}」要確認，不能綁在音量鍵"
                    return@OutlineButton
                }
                onSave(
                    VolumeBinding(
                        id = original?.id ?: java.util.UUID.randomUUID().toString(),
                        pattern = pattern, target = choice.target, action = choice.action, params = choice.params,
                        enabled = original?.enabled ?: true, appLabel = choice.appLabel, actionTitle = choice.actionTitle,
                    ),
                )
            }
            OutlineButton("取消", onClick = onCancel)
        }
    }
}
