package tw.hoonsor.voicehub.ui

import android.app.StatusBarManager
import android.content.ComponentName
import android.graphics.drawable.Icon as AndroidIcon
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import kotlinx.coroutines.launch
import org.json.JSONObject
import tw.hoonsor.voicehub.Graph
import tw.hoonsor.voicehub.R
import tw.hoonsor.voicehub.agent.AgentApi
import tw.hoonsor.voicehub.agent.AgentCatalog
import tw.hoonsor.voicehub.agent.AgentResult
import tw.hoonsor.voicehub.panel.IconSpec
import tw.hoonsor.voicehub.panel.PanelButton
import tw.hoonsor.voicehub.panel.PanelConfig
import tw.hoonsor.voicehub.panel.PanelControl
import tw.hoonsor.voicehub.panel.PanelLayout
import kotlin.math.roundToInt
import tw.hoonsor.voicehub.panel.PanelPaging
import tw.hoonsor.voicehub.panel.PanelPresets
import tw.hoonsor.voicehub.panel.PanelTileService
import tw.hoonsor.voicehub.ui.theme.C

/**
 * 「按鈕」分頁：編輯浮動按鈕面板。
 * 每顆按鈕綁一個動作（系統功能或其他自建 APP 的 Agent API 動作），可設圖示、群組、標籤；長按 ≡ 拖曳排序。
 * 面板從通知列的快速設定磚「按鈕面板」開關。改了立刻存檔，開著的面板也會跟著重畫。
 */

private val pagePad = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp)
private val LAYOUT_PRESETS = listOf(3 to 2, 2 to 3, 1 to 6, 6 to 1, 4 to 3, 2 to 2, 4 to 2)
private const val UNGROUPED = "未分組"

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PanelScreen() {
    val ctx = LocalContext.current
    val s = Graph.settings
    var config by remember { mutableStateOf(PanelConfig.parse(s.panelConfig)) }
    var editing by remember { mutableStateOf<PanelButton?>(null) }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<PanelButton?>(null) }
    var tagFilter by remember { mutableStateOf("") }
    var tileMsg by remember { mutableStateOf("") }
    val showing by PanelControl.showing.collectAsState()
    val catalogs by Graph.registry.catalogs.collectAsState()
    LaunchedEffect(Unit) { runCatching { Graph.registry.refresh() } }
    // 在面板上直接調了大小：重讀設定
    val externalEdits by PanelControl.externalEdits.collectAsState()
    LaunchedEffect(externalEdits) { if (externalEdits > 0) config = PanelConfig.parse(s.panelConfig) }

    fun save(c: PanelConfig) {
        val n = c.copy(buttons = PanelPaging.normalize(c.buttons))
        config = n
        s.panelConfig = n.toJson().toString()
        PanelControl.refresh(ctx)
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pagePad), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // ---- 面板開關 ----
        Card {
            Text("按鈕面板", color = C.text, style = MaterialTheme.typography.titleMedium)
            Text(
                "把常用功能放成一排按鈕，浮在螢幕上方，按一下就執行。從通知列下拉的快速設定磚「按鈕面板」開關；面板可拖曳標題列移動、左右箭頭換頁、點中間文字切換群組。",
                color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp),
            )
            if (!PanelControl.canDraw(ctx)) {
                Text("要先允許「顯示在其他應用程式上層」，按「顯示面板」會帶你去設定。", color = C.warn, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
                OutlineButton(if (showing) "關閉面板" else "顯示面板", icon = Glyph.Pad, primary = !showing) { PanelControl.toggle(ctx) }
                OutlineButton("加到快速設定") {
                    if (Build.VERSION.SDK_INT >= 33) {
                        ctx.getSystemService(StatusBarManager::class.java).requestAddTileService(
                            ComponentName(ctx, PanelTileService::class.java), "按鈕面板",
                            AndroidIcon.createWithResource(ctx, R.drawable.ic_tile), ctx.mainExecutor,
                        ) { code -> tileMsg = if (code <= 1) "已加入（或原本就有）" else "沒有加入（代碼 $code）" }
                    } else {
                        tileMsg = "請下拉通知列 › 編輯 › 把「按鈕面板」拖進去"
                    }
                }
            }
            if (tileMsg.isNotBlank()) Text(tileMsg, color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
        }

        // ---- 排版 ----
        LayoutCard(config.layout, config.groups()) { save(config.copy(layout = it)) }

        // ---- 按鈕清單 ----
        Card {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("按鈕（${config.buttons.size} 個）", color = C.text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                OutlineButton("新增按鈕", icon = Glyph.Check, primary = true) { adding = true }
            }
            Text("長按左邊的 ≡ 上下拖曳排序；群組右邊的 ▲▼ 整組移動。面板上的順序就是這裡的順序。", color = C.dim, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
            val tags = config.tags()
            if (tags.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                ChipRow(listOf("" to "全部標籤") + tags.map { it to "#$it" }, tagFilter) { tagFilter = it }
            }
            if (config.buttons.isEmpty()) {
                Text("還沒有按鈕。按「新增按鈕」，可以從常用功能（手電筒、播放/暫停…）一鍵帶入，或綁定其他 APP 的動作。", color = C.dim, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 10.dp))
            }
            val groupOrder = config.buttons.map { it.group }.distinct()
            groupOrder.forEachIndexed { gi, g ->
                val section = config.buttons.filter { it.group == g && (tagFilter.isBlank() || tagFilter in it.tags) }
                if (section.isEmpty()) return@forEachIndexed
                Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(g.ifBlank { UNGROUPED }, color = C.accent, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                    if (groupOrder.size > 1) {
                        SmallText("▲", enabled = gi > 0) { save(config.copy(buttons = PanelPaging.moveGroup(config.buttons, g, -1))) }
                        Spacer(Modifier.width(6.dp))
                        SmallText("▼", enabled = gi < groupOrder.size - 1) { save(config.copy(buttons = PanelPaging.moveGroup(config.buttons, g, 1))) }
                    }
                }
                DraggableSection(
                    section, catalogs,
                    onMove = { fromId, toId -> save(config.copy(buttons = PanelPaging.moveById(config.buttons, fromId, toId))) },
                    onToggle = { b, on -> save(config.copy(buttons = config.buttons.map { if (it.id == b.id) it.copy(enabled = on) else it })) },
                    onEdit = { editing = it },
                )
            }
        }
    }

    if (adding || editing != null) {
        ButtonEditor(
            original = editing, config = config, catalogs = catalogs,
            onDismiss = { adding = false; editing = null },
            onDelete = { deleting = it; editing = null },
            onSave = { b ->
                val list = if (config.buttons.any { it.id == b.id }) config.buttons.map { if (it.id == b.id) b else it } else config.buttons + b
                save(config.copy(buttons = list)); adding = false; editing = null
            },
        )
    }
    deleting?.let { b ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("刪除按鈕") },
            text = { Text("要刪除「${b.label}」嗎？") },
            confirmButton = { TextButton({ save(config.copy(buttons = config.buttons.filter { it.id != b.id })); deleting = null }) { Text("刪除") } },
            dismissButton = { TextButton({ deleting = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun SmallText(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Text(
        text, color = if (enabled) C.textSoft else C.dim, style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(C.surfaceHi).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

/** 一個群組的按鈕列：長按 ≡ 拖曳，放開時依位移換位置 */
@Composable
private fun DraggableSection(
    items: List<PanelButton>,
    catalogs: List<AgentCatalog>,
    onMove: (String, String) -> Unit,
    onToggle: (PanelButton, Boolean) -> Unit,
    onEdit: (PanelButton) -> Unit,
) {
    var dragId by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var rowPx by remember { mutableIntStateOf(1) }
    val from = items.indexOfFirst { it.id == dragId }
    val target = if (from >= 0) PanelPaging.dragTarget(from, dragOffset, rowPx.toFloat(), items.size) else -1
    Column(Modifier.fillMaxWidth()) {
        items.forEachIndexed { i, b ->
            val dragging = b.id == dragId
            // 拖曳中其他列讓位
            val shift = when {
                from < 0 || dragging -> 0f
                from < target && i in (from + 1)..target -> -rowPx.toFloat()
                from > target && i in target until from -> rowPx.toFloat()
                else -> 0f
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .onSizeChanged { if (it.height > 0) rowPx = it.height }
                    .zIndex(if (dragging) 1f else 0f)
                    .graphicsLayer { translationY = if (dragging) dragOffset else shift; if (dragging) { shadowElevation = 12f; alpha = 0.92f } },
            ) {
                ButtonRow(
                    b, catalogs, dragging,
                    handle = Modifier.pointerInput(b.id, items.size) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { dragId = b.id; dragOffset = 0f },
                            onDrag = { change, amount -> change.consume(); dragOffset += amount.y },
                            onDragEnd = {
                                val f = items.indexOfFirst { it.id == dragId }
                                val t = PanelPaging.dragTarget(f, dragOffset, rowPx.toFloat(), items.size)
                                val id = dragId
                                dragId = null; dragOffset = 0f
                                if (id != null && f >= 0 && t != f) onMove(id, items[t].id)
                            },
                            onDragCancel = { dragId = null; dragOffset = 0f },
                        )
                    },
                    onToggle = { onToggle(b, it) },
                    onEdit = { onEdit(b) },
                )
            }
        }
    }
}

@Composable
private fun ButtonRow(
    b: PanelButton,
    catalogs: List<AgentCatalog>,
    dragging: Boolean,
    handle: Modifier,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
) {
    val missing = catalogs.size > 1 && Graph.registry.resolve(b.target, b.action) == null
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (dragging) C.surfaceHi else C.field)
            .border(1.dp, if (dragging) C.accent else C.border, RoundedCornerShape(14.dp))
            .clickable(onClick = onEdit)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("≡", color = C.muted, style = MaterialTheme.typography.titleLarge, modifier = handle.padding(horizontal = 8.dp, vertical = 4.dp))
        IconPreview(b.icon, 40)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(b.label, color = if (b.enabled) C.text else C.dim, style = MaterialTheme.typography.bodyLarge)
            Text(
                "${b.appLabel.ifBlank { b.target }}・${b.actionTitle.ifBlank { b.action }}" + if (b.params.length() > 0) "（${paramsText(b.params)}）" else "",
                color = if (missing) C.warn else C.muted, style = MaterialTheme.typography.bodySmall, maxLines = 1,
            )
            if (b.tags.isNotEmpty()) Text(b.tags.joinToString(" ") { "#$it" }, color = C.dim, style = MaterialTheme.typography.bodySmall)
            if (missing) Text("找不到這個動作：APP 沒裝、沒開放或改版了", color = C.warn, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = b.enabled, onCheckedChange = onToggle)
    }
}

/** 排版：一頁幾欄幾列、按鈕大小、文字、透明度、顯示哪個群組 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LayoutCard(layout: PanelLayout, groups: List<String>, onChange: (PanelLayout) -> Unit) {
    Card {
        Text("排版", color = C.text, style = MaterialTheme.typography.titleMedium)
        Text("一頁 ${layout.cols} 欄 × ${layout.rows} 列＝${layout.perPage} 個按鈕，超過的放到下一頁。", color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LAYOUT_PRESETS.forEach { (c, r) ->
                val on = layout.cols == c && layout.rows == r
                PillText("$c × $r" + when { c > r -> " 橫" ; c < r -> " 直"; else -> "" }, on) { onChange(layout.copy(cols = c, rows = r)) }
            }
        }
        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Stepper("欄", layout.cols) { onChange(layout.copy(cols = it)) }
            Spacer(Modifier.width(16.dp))
            Stepper("列", layout.rows) { onChange(layout.copy(rows = it)) }
        }
        var size by remember(layout.sizeDp) { mutableFloatStateOf(layout.sizeDp.toFloat()) }
        Text("按鈕大小 ${size.toInt()}dp", color = C.muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 12.dp, bottom = 6.dp))
        ChipRow(PanelLayout.SIZES.map { (dp, name) -> dp.toString() to name }, layout.sizeDp.toString()) { onChange(layout.copy(sizeDp = it.toInt())) }
        Slider(
            value = size,
            onValueChange = { size = tw.hoonsor.voicehub.panel.PanelLogic.snapSize(it).toFloat() },
            valueRange = tw.hoonsor.voicehub.panel.PanelLogic.MIN_SIZE_DP.toFloat()..tw.hoonsor.voicehub.panel.PanelLogic.MAX_SIZE_DP.toFloat(),
            onValueChangeFinished = { onChange(layout.copy(sizeDp = size.toInt())) },
        )
        Text("面板開著時，也可以直接拖面板右下角的斜線、或用兩指縮放來調大小；拖面板左右邊框可以加減欄數、拖下邊框可以加減列數。", color = C.dim, style = MaterialTheme.typography.bodyMedium)
        ToggleRow("按鈕下方顯示名稱", "", layout.showLabels) { onChange(layout.copy(showLabels = it)) }
        var op by remember(layout.opacity) { mutableFloatStateOf(layout.opacity) }
        Text("面板背景不透明度 ${(op * 100).roundToInt()}%（越往左越透明）", color = C.muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 6.dp))
        Slider(
            value = op,
            onValueChange = { op = (it * 20).roundToInt() / 20f },
            valueRange = PanelLayout.MIN_OPACITY..1f,
            onValueChangeFinished = { onChange(layout.copy(opacity = op)) },
        )
        if (groups.isNotEmpty()) {
            Text("面板預設顯示", color = C.muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 6.dp, bottom = 6.dp))
            ChipRow(listOf("" to "全部") + groups.map { it to it }, layout.group) { onChange(layout.copy(group = it)) }
        }
    }
}

@Composable
private fun PillText(text: String, on: Boolean, onClick: () -> Unit) {
    Text(
        text,
        color = if (on) C.onAccent else C.textSoft,
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            .background(if (on) C.accent else C.surfaceHi)
            .border(1.dp, if (on) C.accent else C.borderHi, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

@Composable
private fun Stepper(label: String, value: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = C.muted, style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.width(8.dp))
        SmallText("－", enabled = value > 1) { onChange((value - 1).coerceAtLeast(1)) }
        Text("$value", color = C.text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 12.dp))
        SmallText("＋", enabled = value < PanelLayout.MAX) { onChange((value + 1).coerceAtMost(PanelLayout.MAX)) }
    }
}

/** 新增／編輯一顆按鈕（全螢幕對話框） */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ButtonEditor(
    original: PanelButton?,
    config: PanelConfig,
    catalogs: List<AgentCatalog>,
    onDismiss: () -> Unit,
    onDelete: (PanelButton) -> Unit,
    onSave: (PanelButton) -> Unit,
) {
    var label by remember { mutableStateOf(original?.label.orEmpty()) }
    var group by remember { mutableStateOf(original?.group.orEmpty()) }
    var tags by remember { mutableStateOf(original?.tags?.joinToString("、").orEmpty()) }
    var icon by remember { mutableStateOf(original?.icon ?: IconSpec()) }
    var enabled by remember { mutableStateOf(original?.enabled ?: true) }
    var picking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("" to (null as Boolean?)) }
    var pickerKey by remember { mutableIntStateOf(0) }
    var preset by remember { mutableStateOf<Triple<String, String, JSONObject>?>(null) }
    val scope = rememberCoroutineScope()
    val builtinPkg = catalogs.firstOrNull { it.builtin }?.packageName ?: Graph.app.packageName

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
                .fillMaxSize()
                .background(C.bg)
                .systemBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            Text(if (original == null) "新增按鈕" else "編輯按鈕", color = C.text, style = MaterialTheme.typography.titleLarge)

            if (original == null) {
                Text("常用功能（點一下帶入）", color = C.muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 12.dp, bottom = 6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PanelPresets.all.forEach { p ->
                        PillText(p.label, false) {
                            label = p.label
                            icon = IconSpec("builtin", p.icon)
                            preset = Triple(builtinPkg, p.action, p.params)
                            pickerKey++
                        }
                    }
                }
            }

            Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(72.dp).clip(RoundedCornerShape(16.dp)).background(C.surfaceHi).clickable { picking = true },
                    contentAlignment = Alignment.Center,
                ) { IconPreview(icon, 56) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    OutlineButton("換圖示") { picking = true }
                    Text("內建像素圖示、網路搜尋或相簿圖片", color = C.dim, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                }
            }
            Spacer(Modifier.height(10.dp))
            Field("名稱", label, { label = it; result = "" to null }, placeholder = "例如：抓寶可夢")
            Spacer(Modifier.height(10.dp))
            Field("群組（可不填）", group, { group = it }, placeholder = "例如：遊戲、音樂、工作")
            val groups = config.groups()
            if (groups.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    groups.forEach { g -> PillText(g, g == group) { group = if (group == g) "" else g } }
                }
            }
            Spacer(Modifier.height(10.dp))
            Field("標籤（好幾個用「、」分開，可不填）", tags, { tags = it }, placeholder = "例如：常用、戶外")
            val allTags = config.tags()
            if (allTags.isNotEmpty()) {
                val mine = splitTags(tags)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    allTags.forEach { t ->
                        PillText("#$t", t in mine) { tags = (if (t in mine) mine - t else mine + t).joinToString("、") }
                    }
                }
            }

            // 帶入常用功能時重建選擇器，讓下拉選單跟著換
            val init = preset
            val picker = androidx.compose.runtime.key(pickerKey) {
                rememberActionPickerState(init?.first ?: original?.target, init?.second ?: original?.action, init?.third ?: original?.params, catalogs)
            }
            ActionPicker(picker, catalogs, excluded = emptySet(), destructiveNote = "這個動作要確認：在面板上要連按兩次才會執行。")

            ToggleRow("啟用（關掉就不出現在面板上）", "", enabled) { enabled = it }
            if (picker.error.isNotBlank()) Text(picker.error, color = C.danger, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
            ResultText(result.first, result.second)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
                OutlineButton("存檔", icon = Glyph.Check, primary = true) {
                    val choice = picker.build(catalogs) ?: return@OutlineButton
                    if (label.isBlank()) { picker.error = "請填名稱"; return@OutlineButton }
                    onSave(
                        PanelButton(
                            id = original?.id ?: java.util.UUID.randomUUID().toString(),
                            label = label.trim(), group = group.trim(), tags = splitTags(tags), icon = icon,
                            target = choice.target, action = choice.action, params = choice.params,
                            appLabel = choice.appLabel, actionTitle = choice.actionTitle, enabled = enabled,
                        ),
                    )
                }
                OutlineButton("試一次", icon = Glyph.Play) {
                    val choice = picker.build(catalogs) ?: return@OutlineButton
                    result = "執行中…" to null
                    scope.launch {
                        val r = runCatching { Graph.registry.execute(choice.target, choice.action, choice.params) }
                            .getOrElse { AgentResult.fail(AgentApi.INTERNAL, it.message ?: it.javaClass.simpleName) }
                        result = when {
                            r.ok -> r.summary.ifBlank { "完成" } to true
                            r.errorCode == AgentApi.NEEDS_CONFIRMATION -> "這個動作要確認，請在面板上連按兩次" to null
                            else -> "失敗：${r.errorMessage}" to false
                        }
                    }
                }
                OutlineButton("取消", onClick = onDismiss)
            }
            if (original != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    OutlineButton("複製一份") {
                        val choice = picker.build(catalogs) ?: return@OutlineButton
                        onSave(
                            PanelButton(
                                id = java.util.UUID.randomUUID().toString(), label = label.trim() + "（複製）", group = group.trim(),
                                tags = splitTags(tags), icon = icon, target = choice.target, action = choice.action, params = choice.params,
                                appLabel = choice.appLabel, actionTitle = choice.actionTitle, enabled = enabled,
                            ),
                        )
                    }
                    OutlineButton("刪除", icon = Glyph.Cross) { onDelete(original) }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (picking) {
        IconPickerDialog(icon, onDismiss = { picking = false }) { icon = it; picking = false }
    }
}

private fun splitTags(text: String): List<String> = text.split(Regex("[、，,#\\s]+")).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
