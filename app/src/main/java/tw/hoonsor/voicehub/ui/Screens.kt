package tw.hoonsor.voicehub.ui

import android.Manifest
import android.app.StatusBarManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon as AndroidIcon
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings as SysSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.json.JSONObject
import tw.hoonsor.voicehub.Graph
import tw.hoonsor.voicehub.R
import tw.hoonsor.voicehub.agent.AgentCatalog
import tw.hoonsor.voicehub.agent.Risk
import tw.hoonsor.voicehub.ai.AiException
import tw.hoonsor.voicehub.ai.ChatMessage
import tw.hoonsor.voicehub.ai.LlmClient
import tw.hoonsor.voicehub.ai.ProviderPolicy
import androidx.compose.material3.Icon
import tw.hoonsor.voicehub.assistant.AssistTileService
import tw.hoonsor.voicehub.assistant.VolumeAccessibilityService
import tw.hoonsor.voicehub.assistant.VolumeGestureService
import tw.hoonsor.voicehub.voice.VolumePattern
import tw.hoonsor.voicehub.voice.VolumeSpeed
import tw.hoonsor.voicehub.data.Settings
import tw.hoonsor.voicehub.data.SttEngine
import tw.hoonsor.voicehub.ui.theme.C

private val pagePadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp)

// ===================== 動作目錄 =====================

@Composable
fun CatalogScreen() {
    val catalogs by Graph.registry.catalogs.collectAsStateWithLifecycle()
    val remotes by Graph.registry.remotes.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    val refresh: () -> Unit = {
        loading = true
        scope.launch { runCatching { Graph.registry.refresh() }; loading = false }
    }
    LaunchedEffect(Unit) { refresh() }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "可用語音控制的 APP：${catalogs.size} 個，動作 ${catalogs.sumOf { it.actions.size }} 個",
                    color = C.textSoft, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
                )
                OutlineButton(if (loading) "掃描中" else "重新掃描", icon = Glyph.Refresh, enabled = !loading, onClick = refresh)
            }
        }
        val broken = remotes.filter { it.catalog == null }
        if (broken.isNotEmpty()) {
            item {
                Card {
                    Text("連不上的 APP", color = C.warn, style = MaterialTheme.typography.titleMedium)
                    broken.forEach {
                        Spacer(Modifier.height(6.dp))
                        Text("${it.label}：${it.error}", color = C.muted, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        items(catalogs, key = { it.packageName }) { CatalogCard(it) }
        if (remotes.isEmpty()) {
            item {
                Text("目前還沒有其他 APP 開放 Hoonsor Agent API。鬧鐘、照片整理箱等 APP 補上 API 並用同一把簽章安裝後，重新掃描就會出現在這裡。", color = C.dim, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(4.dp),
                )
            }
        }
    }
}

@Composable
private fun CatalogCard(c: AgentCatalog) {
    // 預設收合：APP 多時展開會很長（倬 2026-12-12）
    var open by remember { mutableStateOf(false) }
    Card {
        Row(Modifier.fillMaxWidth().clickable { open = !open }, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(c.app, color = C.text, style = MaterialTheme.typography.titleMedium)
                Text("${c.packageName}　v${c.version}　${c.actions.size} 個動作", color = C.dim, style = MaterialTheme.typography.labelMedium)
            }
            Text(if (open) "收合" else "展開", color = C.accent, style = MaterialTheme.typography.labelLarge)
        }
        if (open) {
            c.actions.forEach { a ->
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RiskBadge(a.risk)
                    Spacer(Modifier.size(8.dp))
                    Text(a.title, color = C.textSoft, style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.size(6.dp))
                    Text(a.name, color = C.dim, style = MaterialTheme.typography.labelMedium)
                }
                if (a.examples.isNotEmpty()) {
                    Text("「" + a.examples.joinToString("」「") + "」", color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 4.dp, top = 2.dp))
                }
            }
        }
    }
}

@Composable
private fun RiskBadge(risk: Risk) {
    val (label, color) = when (risk) {
        Risk.READ -> "查詢" to C.auroraTeal
        Risk.REVERSIBLE -> "可復原" to C.auroraBlue
        Risk.DESTRUCTIVE -> "需確認" to C.danger
    }
    Text(
        label, color = color, style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).border(1.dp, color.copy(alpha = 0.6f), RoundedCornerShape(8.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

// ===================== API 測試台 =====================

@Composable
fun TestBenchScreen() {
    val catalogs by Graph.registry.catalogs.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var target by remember { mutableStateOf(catalogs.first().packageName) }
    val catalog = catalogs.firstOrNull { it.packageName == target } ?: catalogs.first()
    var action by remember(target) { mutableStateOf(catalog.actions.firstOrNull()?.name.orEmpty()) }
    var params by remember(target, action) { mutableStateOf(skeleton(catalog, action)) }
    var dryRun by remember { mutableStateOf(true) }
    var output by remember(target, action) { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pagePadding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("直接呼叫任一 APP 的 Agent API，不經過 AI。", color = C.muted, style = MaterialTheme.typography.bodyMedium)
        SectionTitle("APP")
        ChipRow(catalogs.map { it.packageName to it.app }, target) { target = it }
        SectionTitle("動作")
        ChipRow(catalog.actions.map { it.name to it.title }, action) { action = it }
        catalog.action(action)?.let { spec ->
            Text(spec.description, color = C.muted, style = MaterialTheme.typography.bodyMedium)
            Text("參數規格：" + tw.hoonsor.voicehub.ai.Planner.compactSchema(spec.params), style = Mono)
        }
        Field("params（JSON）", params, { params = it }, mono = true, minLines = 4)
        ToggleRow("試跑（dryRun）", "只檢查參數，不真的執行", dryRun) { dryRun = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlineButton("執行", icon = Glyph.Play, primary = true, enabled = !running) {
                val p = runCatching { JSONObject(params.ifBlank { "{}" }) }.getOrElse {
                    output = "params 不是合法 JSON：${it.message}"
                    return@OutlineButton
                }
                running = true
                scope.launch {
                    val r = Graph.registry.execute(target, action, p, dryRun = dryRun, utterance = "（測試台）")
                    output = r.toJson("bench").toString(2)
                    running = false
                }
            }
            OutlineButton("describe") { output = catalog.toDescribeJson().toString(2) }
        }
        if (output.isNotBlank()) {
            Card { SelectionContainer { Text(output, style = Mono) } }
        }
    }
}

private fun skeleton(c: AgentCatalog, action: String): String {
    val spec = c.action(action) ?: return "{}"
    val props = spec.params.optJSONObject("properties") ?: return "{}"
    val req = spec.params.optJSONArray("required")
    val out = JSONObject()
    for (i in 0 until (req?.length() ?: 0)) {
        val k = req!!.optString(i)
        val p = props.optJSONObject(k) ?: continue
        out.put(
            k,
            when (p.optString("type")) {
                "integer", "number" -> p.optInt("minimum", 0)
                "boolean" -> true
                "array" -> org.json.JSONArray()
                else -> p.optJSONArray("enum")?.optString(0) ?: ""
            },
        )
    }
    return out.toString(2)
}

@Composable
internal fun ChipRow(items: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { (key, label) -> ChoiceChip(label, key == selected) { onSelect(key) } }
    }
}

/** 跟 [ChipRow] 一樣，但放不下時換行，每個選項都看得到（分享畫面用） */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun ChipFlow(items: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { (key, label) -> ChoiceChip(label, key == selected) { onSelect(key) } }
    }
}

@Composable
private fun ChoiceChip(label: String, on: Boolean, onClick: () -> Unit) {
    Text(
        label,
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

// ===================== 健康檢查 =====================

@Composable
fun HealthScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    val remotes by Graph.registry.remotes.collectAsStateWithLifecycle()
    val s = Graph.settings

    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val askContacts = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    var ttsMsg by remember { mutableStateOf("") }
    var tileMsg by remember { mutableStateOf("") }

    // tick 變動時重新讀狀態
    val mic = remember(tick) { ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
    val contacts = remember(tick) { ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED }
    val assistant = remember(tick) { ctx.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT) }
    val hasLlm = remember(tick) { s.hasLlm }
    val hasGroq = remember(tick) { s.hasGroq }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pagePadding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HealthItem("麥克風權限", if (mic) "已允許" else "必須允許才能用語音", mic) {
            if (!mic) OutlineButton("允許", primary = true) { askMic.launch(Manifest.permission.RECORD_AUDIO) }
        }
        HealthItem(
            "預設數位助理（長按電源鍵叫出）",
            if (assistant) "已設定為預設數位助理" else "還沒設定",
            assistant,
            help = if (assistant) "" else "ColorOS：設定 › 應用程式 › 預設應用程式 › 數位助理應用程式 › 選「語音總控」。再到 設定 › 其他設定 › 電源鍵 › 長按電源鍵 › 選「語音助理」。",
        ) {
            OutlineButton("去設定", primary = !assistant) { openAssistantSettings(ctx) }
        }
        HealthItem(
            "AI 金鑰",
            when {
                hasLlm && hasGroq -> "主力 AI 與 Groq 都已設定"
                hasGroq -> "只有 Groq：語音辨識可用，AI 用 Groq 備援模型"
                hasLlm -> "沒有 Groq key：語音辨識改用 Android 內建"
                else -> "都沒設定：只能用離線固定句型。到「設定」填入 API key"
            },
            if (hasLlm && hasGroq) true else if (hasLlm || hasGroq) null else false,
        ) {}
        var dispatchMsg by remember { mutableStateOf("" to (null as Boolean?)) }
        val queued = remember(tick) { Graph.dispatch.queue.size }
        HealthItem(
            "語音派工（利姆路）",
            dispatchMsg.first.ifBlank { "需要手機的 Tailscale VPN 開著。" } + if (queued > 0) "\n暫存未送出：$queued 筆" else "",
            dispatchMsg.second ?: if (queued > 0) false else null,
        ) {
            OutlineButton("測試連線", icon = Glyph.Bolt) {
                dispatchMsg = "連線中…" to null
                scope.launch {
                    dispatchMsg = Graph.dispatch.client.health().fold(
                        { ok -> if (ok) "派工網站連線正常" to true else "網站有回應但狀態異常" to false },
                        { e -> "連不上（${e.message}）：請確認 Tailscale 有開" to false },
                    )
                }
            }
            if (queued > 0) {
                OutlineButton("立即補送", icon = Glyph.Refresh) {
                    scope.launch {
                        val rep = Graph.dispatch.queue.flush(Graph.dispatch.client)
                        dispatchMsg = (if (rep.remaining > 0) "仍連不上，還有 ${rep.remaining} 筆暫存" else "補送完成：${rep.sent} 筆" + if (rep.rejected.isNotEmpty()) "，被拒收 ${rep.rejected.size} 筆" else "") to (rep.remaining == 0)
                        tick++
                    }
                }
            }
        }
        var shareMsg by remember { mutableStateOf("") }
        val sharePending = remember(tick) { Graph.references.size }
        HealthItem(
            "送 AI 學習",
            shareMsg.ifBlank { "需要手機的 Tailscale 開著、A 電腦開機" } + if (sharePending > 0) "\n待補送：$sharePending 筆" else "",
            if (sharePending > 0) false else null,
            help = "在相簿、截圖或 YouTube 按分享 › 送 AI 學習，預設由 AI 自動決定，也可以自己選要學什麼。",
        ) {
            if (sharePending > 0) OutlineButton("立即補送", icon = Glyph.Refresh) {
                scope.launch {
                    val rep = Graph.references.flush()
                    shareMsg = if (rep.remaining > 0) "仍連不上，還有 ${rep.remaining} 筆" else "補送完成：${rep.sent} 筆"
                    tick++
                }
            }
        }
        HealthItem("中文語音朗讀", ttsMsg.ifBlank { "按測試聽聽看；沒聲音請到系統「文字轉語音」安裝中文語音" }, null) {
            OutlineButton("測試朗讀", icon = Glyph.Play) {
                scope.launch {
                    Graph.speaker.awaitReady()
                    ttsMsg = if (Graph.speaker.hasChinese()) {
                        "中文語音可用" + (Graph.speaker.currentVoiceName()?.let { "；目前聲音：$it（在 設定 › 語音與朗讀 更換）" } ?: "")
                    } else {
                        "找不到中文語音（或尚未初始化，請再按一次）"
                    }
                    Graph.speaker.speak("你好，我是語音總控。", s.speechRate)
                }
            }
        }
        HealthItem("聯絡人權限（選用）", if (contacts) "可以用名字撥號、傳簡訊" else "允許後可以說「打電話給某某」", if (contacts) true else null) {
            if (!contacts) OutlineButton("允許") { askContacts.launch(Manifest.permission.READ_CONTACTS) }
        }
        HealthItem("快速設定磚", tileMsg.ifBlank { "加入下拉選單，一鍵叫出語音總控" }, null) {
            OutlineButton("加入") {
                if (Build.VERSION.SDK_INT >= 33) {
                    ctx.getSystemService(StatusBarManager::class.java).requestAddTileService(
                        ComponentName(ctx, AssistTileService::class.java), "語音總控",
                        AndroidIcon.createWithResource(ctx, R.drawable.ic_tile), ctx.mainExecutor,
                    ) { code -> tileMsg = if (code <= 1) "已加入（或原本就有）" else "沒有加入（代碼 $code）" }
                } else {
                    tileMsg = "請下拉通知列 › 編輯 › 把「語音總控」拖進去"
                }
            }
        }
        HealthItem(
            "ColorOS 自啟動與關聯啟動",
            "其他 APP 被呼叫時沒有回應才需要調",
            null,
            help = "請到 手機管家 › 權限隱私 › 自啟動管理，把語音總控與被控制的 APP 都打開「允許自啟動」與「允許關聯啟動」；電池也設為「不最佳化」。",
        ) {
            OutlineButton("應用程式資訊") {
                ctx.startActivity(Intent(SysSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        val bad = remotes.count { it.error != null }
        FoldSection("health", "remotes", "已連線的 APP（Agent API）", if (remotes.isEmpty()) "還沒有找到" else "${remotes.size} 個" + if (bad > 0) "，$bad 個連不上" else "，都正常", if (bad > 0) C.warn else C.muted) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (remotes.isEmpty()) {
            Text("還沒有找到其他實作 Agent API 的 APP。", color = C.dim, style = MaterialTheme.typography.bodyMedium)
        }
        remotes.forEach { r ->
            var detail by remember(r.packageName) { mutableStateOf("") }
            HealthItem(r.label, r.error ?: detail.ifBlank { "describe 正常，${r.catalog?.actions?.size ?: 0} 個動作" }, r.error == null) {
                OutlineButton("health") {
                    scope.launch {
                        val h = Graph.registry.health(r)
                        detail = h?.toString() ?: "超過 5 秒沒有回應"
                    }
                }
            }
        }
        OutlineButton("重新掃描", icon = Glyph.Refresh) { scope.launch { Graph.registry.refresh() } }
        }
        }
    }
}

private fun openAssistantSettings(ctx: Context) {
    val intents = listOf(
        Intent(SysSettings.ACTION_VOICE_INPUT_SETTINGS),
        Intent(SysSettings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
        Intent(SysSettings.ACTION_SETTINGS),
    )
    for (i in intents) {
        if (runCatching { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
    }
}

@Composable
private fun HealthItem(title: String, desc: String, ok: Boolean?, help: String = "", actions: @Composable () -> Unit) {
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(ok)
            Spacer(Modifier.size(10.dp))
            Text(title, color = C.text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(6.dp))
        Text(desc, color = C.muted, style = MaterialTheme.typography.bodyMedium)
        if (help.isNotBlank()) HelpText(help, label = "怎麼設定")
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { actions() }
    }
}

// ===================== 設定 =====================

private fun navLabel(mode: String): String = when (mode) {
    "driving" -> "開車"
    "walking" -> "走路"
    "bicycling" -> "腳踏車"
    "transit" -> "大眾運輸"
    else -> "機車"
}

@Composable
fun SettingsScreen() {
    val s = Graph.settings
    val scope = rememberCoroutineScope()
    var llmBase by remember { mutableStateOf(s.llmBaseUrl) }
    var llmModel by remember { mutableStateOf(s.llmModel) }
    var llmKey by remember { mutableStateOf("") }
    var groqBase by remember { mutableStateOf(s.groqBaseUrl) }
    var sttModel by remember { mutableStateOf(s.sttModel) }
    var fallbackModel by remember { mutableStateOf(s.fallbackModel) }
    var groqKey by remember { mutableStateOf("") }
    var hasLlm by remember { mutableStateOf(s.hasLlm) }
    var hasGroq by remember { mutableStateOf(s.hasGroq) }
    var fallback by remember { mutableStateOf(s.fallbackEnabled) }
    var engine by remember { mutableStateOf(s.sttEngine) }
    var tts by remember { mutableStateOf(s.ttsEnabled) }
    var rate by remember { mutableStateOf(s.speechRate) }
    var autoListen by remember { mutableStateOf(s.autoListen) }
    var autoClose by remember { mutableStateOf(s.autoClose) }
    var dispatchBase by remember { mutableStateOf(s.dispatchBaseUrl) }
    var llmMsg by remember { mutableStateOf("" to (null as Boolean?)) }
    var groqMsg by remember { mutableStateOf("" to (null as Boolean?)) }
    var saved by remember { mutableStateOf("") }
    // 按「測試」時從服務拿到的模型清單（只放記憶體，下次打開設定頁要再測一次）
    var llmModels by remember { mutableStateOf(emptyList<String>()) }
    var groqModels by remember { mutableStateOf(emptyList<String>()) }

    fun save() {
        s.llmBaseUrl = llmBase.ifBlank { Settings.DEFAULT_LLM_BASE }
        s.llmModel = llmModel.ifBlank { Settings.DEFAULT_LLM_MODEL }
        if (llmKey.isNotBlank()) s.llmKey = llmKey
        s.groqBaseUrl = groqBase.ifBlank { Settings.DEFAULT_GROQ_BASE }
        s.sttModel = sttModel.ifBlank { Settings.DEFAULT_STT_MODEL }
        s.fallbackModel = fallbackModel.ifBlank { Settings.DEFAULT_FALLBACK_MODEL }
        if (groqKey.isNotBlank()) s.groqKey = groqKey
        s.fallbackEnabled = fallback
        s.sttEngine = engine
        s.ttsEnabled = tts
        s.speechRate = rate
        s.autoListen = autoListen
        s.autoClose = autoClose
        s.dispatchBaseUrl = dispatchBase.ifBlank { Settings.DEFAULT_DISPATCH_BASE }
        llmKey = ""
        groqKey = ""
        hasLlm = s.hasLlm
        hasGroq = s.hasGroq
        saved = "已儲存"
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pagePadding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 倬 2026-12-12：設定項目太多要拖很久，改成可折疊的目錄，一次只展開一塊
        val host = { url: String -> runCatching { Uri.parse(url).host }.getOrNull().orEmpty().ifBlank { url } }
        val saveRow: @Composable () -> Unit = {
            Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlineButton("儲存", icon = Glyph.Check, primary = true) { save() }
                Spacer(Modifier.size(10.dp))
                Text(saved, color = C.ok, style = MaterialTheme.typography.labelLarge)
            }
        }
        SectionTitle("AI 與連線")
        FoldSection("settings", "llm", "主力 AI（理解指令）", "$llmModel · " + if (hasLlm) "金鑰已設定" else "尚未設定金鑰", if (hasLlm) C.muted else C.warn) {
        Card {
            Field("API 網址（OpenAI 相容）", llmBase, { llmBase = it })
            PolicyNotice(llmBase)
            Spacer(Modifier.height(10.dp))
            ModelField("模型 ID", llmModel, { llmModel = it }, ModelLists.forChat(llmModels))
            Spacer(Modifier.height(10.dp))
            Field("API key", llmKey, { llmKey = it }, secret = true, placeholder = if (hasLlm) "已設定（留空不變）" else "尚未設定")
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlineButton("測試", icon = Glyph.Bolt) {
                    save()
                    llmMsg = "測試中…" to null
                    scope.launch { llmMsg = testChat(s.llmBaseUrl, s.llmModel, s.llmKey) { llmModels = it } }
                }
                if (hasLlm) OutlineButton("清除 key") { s.llmKey = null; hasLlm = false }
            }
            ResultText(llmMsg.first, llmMsg.second)
            saveRow()
        }
        }

        FoldSection("settings", "groq", "Groq（語音轉文字＋AI 備援）", (if (hasGroq) "金鑰已設定" else "尚未設定金鑰") + " · 備援" + if (fallback) "開" else "關", if (hasGroq) C.muted else C.warn) {
        Card {
            Field("API 網址", groqBase, { groqBase = it })
            PolicyNotice(groqBase)
            Spacer(Modifier.height(10.dp))
            ModelField("語音轉文字模型", sttModel, { sttModel = it }, ModelLists.forStt(groqModels))
            var sttFixes by remember { mutableStateOf(s.sttFixes) }
            Field("聽錯對照表（每行一個「聽成=正確」）", sttFixes, { sttFixes = it; s.sttFixes = it }, minLines = 2, placeholder = "泰斯蓋爾=Tailscale\n搜得否=SoundFlow")
            Spacer(Modifier.height(10.dp))
            ModelField("備援 AI 模型", fallbackModel, { fallbackModel = it }, ModelLists.forChat(groqModels))
            Spacer(Modifier.height(10.dp))
            Field("API key", groqKey, { groqKey = it }, secret = true, placeholder = if (hasGroq) "已設定（留空不變）" else "尚未設定")
            Spacer(Modifier.height(6.dp))
            ToggleRow("主力 AI 失敗時改用 Groq", "", fallback) { fallback = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlineButton("測試", icon = Glyph.Bolt) {
                    save()
                    groqMsg = "測試中…" to null
                    scope.launch { groqMsg = testGroq(s) { groqModels = it } }
                }
                if (hasGroq) OutlineButton("清除 key") { s.groqKey = null; hasGroq = false }
            }
            ResultText(groqMsg.first, groqMsg.second)
            saveRow()
        }
        }

        FoldSection("settings", "dispatch", "語音派工（利姆路）", host(dispatchBase)) {
        Card {
            Field("派工網址（經 Tailscale，不需金鑰）", dispatchBase, { dispatchBase = it })
            HelpText("說「派工…」「我有個點子…」「叫利姆路…」開頭，原話會直接送出，不經 AI 改寫。", Modifier.padding(top = 6.dp))
            saveRow()
        }
        }

        FoldSection("settings", "share", "送 AI 學習", "海報工坊、喜好收件匣的網址") {
        Card {
            var workshop by remember { mutableStateOf(s.workshopBaseUrl) }
            Field("海報工坊閘道網址（65 號，海報的圖片）", workshop, { workshop = it; s.workshopBaseUrl = it.ifBlank { Settings.DEFAULT_WORKSHOP_BASE } })
            Spacer(Modifier.height(8.dp))
            var inbox by remember { mutableStateOf(s.inboxBaseUrl) }
            Field("喜好收件匣網址（101 號，AI 判斷、影片、遊戲美術）", inbox, { inbox = it; s.inboxBaseUrl = it.ifBlank { Settings.DEFAULT_INBOX_BASE } })
            Spacer(Modifier.height(8.dp))
            HelpText("經 Tailscale 直接傳到你的電腦，不經過語音總控的 AI。輸入後立刻生效。")
            Spacer(Modifier.height(8.dp))
            val context = LocalContext.current
            var pinMsg by remember { mutableStateOf("") }
            OutlineButton("把分享成果加到桌面") {
                pinMsg = if (tw.hoonsor.voicehub.widget.OutcomeWidgets.requestPin(context)) "" else "這個桌面不能從這裡加，請長按桌面空白處，從小工具清單找「語音總控」的「分享成果」。"
            }
            ResultText(pinMsg, null)
            Spacer(Modifier.height(8.dp))
            var clipTileMsg by remember { mutableStateOf("") }
            HelpText("有些社群 APP 只能複製連結，不能按分享。把「分享剛複製的網址」加進通知列：複製連結後下拉通知列點它，就會開同一個分享畫面，看過再按「送出」。")
            Spacer(Modifier.height(8.dp))
            OutlineButton("把「分享剛複製的網址」加到快速設定") {
                tw.hoonsor.voicehub.share.ClipShareTileService.requestAdd(context) { clipTileMsg = it }
            }
            ResultText(clipTileMsg, null)
        }
        }

        FoldSection("settings", "radar", "新知雷達與 Podcast", "桌面小工具、YouTube 轉 Podcast") {
        Card {
            val context = LocalContext.current
            var pinMsg by remember { mutableStateOf("") }
            HelpText("小工具顯示新知雷達網站最新一批新知，以及 Podcast 做到哪。資料由電腦 A 的語音總機提供。")
            Spacer(Modifier.height(8.dp))
            OutlineButton("把新知雷達加到桌面") {
                pinMsg = if (tw.hoonsor.voicehub.widget.RadarWidgets.requestPin(context)) "" else "這個桌面不能從這裡加，請長按桌面空白處，從小工具清單找「語音總控」的「新知雷達」。"
            }
            ResultText(pinMsg, null)
            Spacer(Modifier.height(8.dp))
            HelpText("YouTube 轉 Podcast：在 YouTube 按分享，選「${context.getString(tw.hoonsor.voicehub.R.string.podcast_share_label)}」就直接送出。NotebookLM 會做成中文 Podcast，做好後出現在 SoundFlow 的 Podcast 分頁。要聽影片原音，請改選 SoundFlow。")
        }
        }

        FoldSection("settings", "studio", "工坊小工具", "選風格、說需求、看作品進度") {
        Card {
            val context = LocalContext.current
            HelpText("把電腦 A 上的工坊網站放到桌面：看最近的作品與製作進度，按「說需求」用說的送出草稿，畫好會通知。")
            tw.hoonsor.voicehub.studio.Studios.ALL.forEach { st ->
                var url by remember(st.key) { mutableStateOf(s.studioUrl(st)) }
                var msg by remember(st.key) { mutableStateOf("" to (null as Boolean?)) }
                Spacer(Modifier.height(12.dp))
                Field("${st.name}網址（經 Tailscale）", url, { url = it; s.setStudioUrl(st, it) })
                Spacer(Modifier.height(8.dp))
                OutlineButton("測試連線", icon = Glyph.Bolt) {
                    msg = "測試中…" to null
                    scope.launch {
                        val raw = tw.hoonsor.voicehub.widget.StudioWidgets.client(st).getRaw("/api/styles", "STYLES")
                        val n = tw.hoonsor.voicehub.studio.StudioModel.parseStyles(raw)?.size
                        msg = if (n != null) "連得到，有 $n 組風格" to true
                        else (tw.hoonsor.voicehub.studio.StudioModel.whyFailed(raw) ?: "工坊的回應看不懂") to false
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlineButton("把${st.name}加到桌面") {
                    msg = if (tw.hoonsor.voicehub.widget.StudioWidgets.requestPin(context, st)) "" to null
                    else "這個桌面不能從這裡加，請長按桌面空白處，從小工具清單找「語音總控」的「${st.name}」。" to false
                }
                ResultText(msg.first, msg.second)
            }
        }
        }

        FoldSection("settings", "bridge", "語音總機（電腦 A 的 Claude 對話）", host(s.bridgeBaseUrl)) {
        Card {
            var bridgeUrl by remember { mutableStateOf(s.bridgeBaseUrl) }
            var bridgeMsg by remember { mutableStateOf("" to (null as Boolean?)) }
            Field("語音總機網址（40 號 session-bridge，經 Tailscale，不需金鑰）", bridgeUrl, { bridgeUrl = it; s.bridgeBaseUrl = it.ifBlank { Settings.DEFAULT_BRIDGE_BASE } })
            Spacer(Modifier.height(8.dp))
            OutlineButton("測試連線", icon = Glyph.Bolt) {
                bridgeMsg = "測試中…" to null
                scope.launch {
                    val t = tw.hoonsor.voicehub.bridge.SessionBridgeClient({ s.bridgeBaseUrl }).health()
                    bridgeMsg = t to (t != tw.hoonsor.voicehub.bridge.SessionBridgeClient.OFFLINE_SPEECH && t != tw.hoonsor.voicehub.bridge.SessionBridgeClient.FORBIDDEN_SPEECH)
                }
            }
            ResultText(bridgeMsg.first, bridgeMsg.second)
            Spacer(Modifier.height(8.dp))
            var bridgeAi by remember { mutableStateOf(s.bridgeAiContext) }
            ToggleRow(
                "讓 AI 看電腦對話內容",
                "切換對話或問狀況後，追問細節時把那個對話最近的內容（電腦端已遮罩身分證、手機、Email、金鑰）交給 AI 回答，答不出來會改問電腦。關掉後 AI 看不到內容；「問它…」照常可用（那是電腦上的 Claude 回答）",
                bridgeAi,
            ) { bridgeAi = it; s.bridgeAiContext = it }
            HelpText("說「語音總控現在做到哪」「找一下利姆路的對話」「有幾個對話」「切換至鍵盤視窗，告訴我目前狀況」「問它第 50 項要測什麼」。回覆一律用手機內建聲音唸。AI 主力或備援是大陸廠牌雲端服務時，不管開關都不給 AI 看內容。輸入後立刻生效。", Modifier.padding(top = 6.dp))
        }
        }

        SectionTitle("語音與叫出")
        FoldSection("settings", "voice", "語音與朗讀", engine.label.substringBefore("（") + " · " + (if (tts) "唸出回覆" else "不唸") + " · 導航預設" + navLabel(s.navMode)) {
        Card {
            Text("語音辨識引擎", color = C.text, style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(8.dp))
            ChipRow(SttEngine.entries.map { it.name to it.label }, engine.name) { engine = SttEngine.valueOf(it) }
            Spacer(Modifier.height(8.dp))
            ToggleRow("唸出回覆", "關掉後只顯示文字", tts) { tts = it }
            Text("朗讀速度", color = C.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 6.dp, bottom = 8.dp))
            ChipRow(listOf("0.9" to "慢", "1.0" to "正常", "1.1" to "稍快", "1.3" to "快"), rate.toString()) { rate = it.toFloat() }
            Spacer(Modifier.height(12.dp))
            VoicePicker(rate)
            Text("導航預設交通方式", color = C.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 10.dp))
            HelpText("說「導航到…」沒講怎麼去時用這個；說「開車去」「走路去」會照你說的。選了立刻生效。", Modifier.padding(bottom = 4.dp))
            var nav by remember { mutableStateOf(s.navMode) }
            ChipRow(
                listOf("motorcycle" to "機車", "driving" to "開車", "walking" to "走路", "bicycling" to "腳踏車", "transit" to "大眾運輸"),
                nav,
            ) { nav = it; s.navMode = it }
            Spacer(Modifier.height(12.dp))
            var places by remember { mutableStateOf(s.places) }
            Field("常用地點（每行一個「名稱=地點」）", places, { places = it; s.places = it }, minLines = 2, placeholder = "家=住家附近好找的地標\n公司=公司地址")
            HelpText("說「回家」「導航去公司」就會導航到這裡寫的地點。地點只存在手機上，AI 只會看到「家」「公司」這些名稱。輸入後立刻生效。", Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(8.dp))
            ToggleRow("連續對話", "回覆完自動再聽下一句（問句一定會再聽）", autoListen) { autoListen = it }
            ToggleRow("跳到其他 APP 後自動關閉", "例如開啟 LINE、導航後收起對話視窗", autoClose) { autoClose = it }
            saveRow()
        }
        }

        FoldSection("settings", "volume", "音量鍵叫出（藍牙耳機也可以）", if (s.volumeGesture) "開啟 · " + VolumePattern.of(s.volumePattern).label else "關閉") { VolumeGestureCard() }

        val bindings = tw.hoonsor.voicehub.voice.VolumeBindings.parse(s.volumeBindings).size
        FoldSection("settings", "bindings", "音量鍵快捷動作", if (bindings > 0) "$bindings 組" else "還沒設定") { VolumeBindingCard() }

        FoldSection("settings", "command", "指令模式（上方膠囊）", if (s.commandOn) "開啟" else "關閉") { CommandModeCard() }

        val customs = tw.hoonsor.voicehub.command.CustomCommands.parse(s.customCommands).size
        FoldSection("settings", "custom", "自訂語音指令", if (customs > 0) "$customs 句" else "還沒有") { CustomCommandCard() }

        if (tw.hoonsor.voicehub.wake.WakeFeature.available) {
            FoldSection("settings", "wake", "喚醒詞（LAB 試用）", if (s.wakeEnabled) "開啟" + if (s.wakeChargingOnly) " · 只在充電時" else "" else "關閉") { WakeWordCard() }
        }

        SectionTitle("每天與維護")
        FoldSection("settings", "brief", "每日行程提醒", if (!s.briefEnabled) "關閉" else if (s.briefWeekendMinute >= 0) "平日 %02d:%02d、週末 %02d:%02d 唸".format(s.briefMinute / 60, s.briefMinute % 60, s.briefWeekendMinute / 60, s.briefWeekendMinute % 60) else "每天 %02d:%02d 唸".format(s.briefMinute / 60, s.briefMinute % 60)) { DailyBriefCard() }

        val ctx = LocalContext.current
        FoldSection("settings", "backup", "自動備份", if (tw.hoonsor.backup.AutoBackup.isEnabled(ctx)) "每天自動備份" else "關閉") { AutoBackupCard() }

        FoldSection("settings", "log", "問題排查紀錄", if (tw.hoonsor.log.HLog.isAutoUpload(ctx)) "自動傳給 Claude" else "手動匯出") { LogCard() }

        Text(
            "API key 以 Android Keystore 加密存在手機上，不會進入系統備份。指令內容會送到上面設定的 AI 服務，請勿用語音處理公務或個資。",
            color = C.dim, style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/**
 * 音量鍵手勢：開關、按法、需要的權限、偵測紀錄。選了立刻生效，不用按儲存。
 * 偵測紀錄用來確認耳機按音量時手機有沒有收到（有些耳機的音量只在耳機內部調整，手機收不到）。
 */
@Composable
private fun VolumeGestureCard() {
    val ctx = LocalContext.current
    val s = Graph.settings
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    var on by remember { mutableStateOf(s.volumeGesture) }
    var pattern by remember { mutableStateOf(s.volumePattern) }
    val running by VolumeGestureService.isRunning.collectAsStateWithLifecycle()
    val events by VolumeGestureService.events.collectAsStateWithLifecycle()
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val overlay = remember(tick) { SysSettings.canDrawOverlays(ctx) }
    val battery = remember(tick) { ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName) }
    val assistant = remember(tick) { ctx.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT) }
    val a11y = remember(tick) { VolumeAccessibilityService.isEnabledInSettings(ctx) }

    Card {
        ToggleRow("用音量鍵叫出語音總控", "會常駐一則「音量鍵待命中」通知；不錄音，只等音量變化", on) {
            on = it
            s.volumeGesture = it
            if (it && Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            VolumeGestureService.sync(ctx)
        }
        Text("按法", color = C.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 6.dp, bottom = 8.dp))
        var patternNote by remember { mutableStateOf("") }
        ChipRow(VolumePattern.entries.map { it.name to it.label }, pattern) {
            // 不能跟音量鍵快捷動作用同一個按法
            val taken = tw.hoonsor.voicehub.voice.VolumeBindings.takenBy(it, tw.hoonsor.voicehub.voice.VolumeBindings.parse(s.volumeBindings))
            if (taken != null) {
                patternNote = "「${VolumePattern.of(it).label}」已經綁給快捷動作「${taken.displayName}」，請先到下面改掉那一組"
                return@ChipRow
            }
            patternNote = ""
            pattern = it
            s.volumePattern = it
            VolumeGestureService.sync(ctx)
        }
        if (patternNote.isNotBlank()) Text(patternNote, color = C.warn, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
        // 叫出的按法是某組快捷動作的開頭（例如 加減加 與自訂的 加減加減）：說明會多等一下
        val longer = tw.hoonsor.voicehub.voice.VolumePatterns.extendedBy(pattern, tw.hoonsor.voicehub.voice.VolumeBindings.parse(s.volumeBindings).map { it.pattern })
        if (longer.isNotEmpty()) {
            val settle = tw.hoonsor.voicehub.voice.VolumeGestureDispatcher.settleFor(VolumeSpeed.of(s.volumeSpeed).gapMs) / 1000.0
            Text("「${VolumePattern.of(pattern).label}」是快捷動作「${longer.joinToString("」「") { tw.hoonsor.voicehub.voice.VolumePatterns.label(it) }}」的開頭：按完要等 $settle 秒沒再按才叫出", color = C.warn, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
        }
        Text("按的速度", color = C.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 10.dp, bottom = 8.dp))
        var speed by remember { mutableStateOf(s.volumeSpeed) }
        ChipRow(VolumeSpeed.entries.map { it.name to it.label }, speed) {
            speed = it
            s.volumeSpeed = it
            VolumeGestureService.sync(ctx)
        }
        HelpText("「加、減、加」最不容易誤觸，按完音量會自動調回原本的值。音量已經最大時按「加」不會有變化，請先調小一格再按；「連按 3 下」在平常快速調音量時也會觸發。手機側邊的音量鍵也有效；螢幕鎖定時照下面的設定。" +
            "用藍牙耳機請選「慢」，並且每一下間隔約 1 秒、不要按太快：OPPO 會把耳機的音量變化延遲送到，按太快時中間幾下會被合併。", Modifier.padding(top = 4.dp), label = "按法與速度說明")
        LockLaunchRow()
        // 備案：關螢幕後播無聲音訊讓音量鍵一定被收到（v0.35.1 起預設關閉，等診斷證實需要再開）
        Text("螢幕關掉後", color = C.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 10.dp, bottom = 8.dp))
        var offMin by remember { mutableStateOf(s.volumeScreenOffMinutes) }
        ChipRow(listOf("0" to "不另外處理", "5" to "5 分鐘內", "10" to "10 分鐘內", "30" to "30 分鐘內", "-1" to "一直能按"), offMin.toString()) {
            offMin = it.toInt()
            s.volumeScreenOffMinutes = offMin
        }
        HelpText("一般不用開：多數情況螢幕關著時音量鍵照樣收得到。只有偵測紀錄裡關螢幕按卻完全沒有「按鍵」紀錄時才試著開：語音總控會在螢幕關掉後播一段聽不到的無聲音訊，讓音量鍵被收到。" +
            "播放期間手機不會進入深度休眠，比較耗電；選「一直能按」整晚都會比較耗電。下次關螢幕起生效。", Modifier.padding(top = 4.dp), label = "為什麼要設時間")
        // 只開快捷動作、沒開叫出時也要看得到權限狀態與偵測紀錄
        if (on || remember(tick) { s.hasVolumeBindings }) {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(running)
                Spacer(Modifier.size(8.dp))
                Text(if (running) "待命中" else "沒有在待命（打開 APP 會自動重新啟動）", color = C.text, style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(if (a11y) true else null)
                Spacer(Modifier.size(8.dp))
                Text(
                    if (a11y) "無障礙服務已開啟：在桌面或其他 APP 裡按也能馬上叫出" else "無障礙服務未開啟：OPPO／ColorOS 在桌面按常常沒反應，建議開啟",
                    color = C.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(if (assistant || overlay || a11y) true else false)
                Spacer(Modifier.size(8.dp))
                Text(
                    when {
                        assistant -> "已是預設數位助理：可以直接跳出對話畫面"
                        overlay -> "已允許顯示在其他應用程式上層：可以直接跳出對話畫面"
                        else -> "缺少「顯示在其他應用程式上層」：只會發通知讓你點"
                    },
                    color = C.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(battery)
                Spacer(Modifier.size(8.dp))
                Text(if (battery) "電池不限制：ColorOS 不會把待命關掉" else "電池最佳化中：ColorOS 可能把待命關掉", color = C.text, style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!a11y) OutlineButton("開啟無障礙服務", primary = true) {
                    ctx.startActivity(Intent(SysSettings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                if (!overlay) OutlineButton("允許上層顯示", primary = !assistant) {
                    ctx.startActivity(Intent(SysSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                if (!battery) OutlineButton("電池不限制") {
                    runCatching {
                        ctx.startActivity(Intent(SysSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }.onFailure {
                        ctx.startActivity(Intent(SysSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
                OutlineButton("應用程式資訊") {
                    ctx.startActivity(Intent(SysSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            HelpText("開啟無障礙服務：設定 › 無障礙 › 已下載的應用程式（或「已安裝的服務」）› 語音總控音量鍵 › 開啟。開關是灰色的話，到 應用程式資訊 › 右上角 ⋮ › 允許受限制的設定，再回來開。只接收音量鍵，不讀取畫面內容。ColorOS 也建議在 手機管家 › 權限隱私 › 自啟動管理 允許語音總控自啟動。", label = "怎麼開無障礙服務", modifier = Modifier.padding(top = 8.dp))

            Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("偵測紀錄", color = C.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                if (events.isNotEmpty()) OutlineButton("清除") { VolumeGestureService.clearLog() }
            }
            Text(
                if (events.isEmpty()) "還沒有紀錄。按耳機或手機的音量鍵，這裡應該會出現「音量 5 → 6」；耳機按了沒有出現，表示這副耳機的音量手機收不到，就不能用這個功能。"
                else events.joinToString("\n"),
                color = if (events.isEmpty()) C.dim else C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/** 網址屬於大陸廠牌雲端或 MiniMax 國際版時，即時顯示資料規範提醒（邊輸入邊更新，不用先儲存） */
@Composable
private fun PolicyNotice(url: String) {
    val n = remember(url) { ProviderPolicy.notice(url) } ?: return
    val color = if (n.danger) C.danger else C.warn
    Spacer(Modifier.height(8.dp))
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(color.copy(alpha = 0.10f))
            .border(1.dp, color.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
            .padding(12.dp),
    ) {
        Icon(Glyph.Cross.takeIf { n.danger } ?: Glyph.Bolt, null, tint = color, modifier = Modifier.size(18.dp))
        Spacer(Modifier.size(8.dp))
        Column {
            Text(n.title, color = color, style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(2.dp))
            Text(n.body, color = C.textSoft, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/**
 * 朗讀聲音：選引擎、選聲音、每個聲音都能試聽。選了立刻生效（不用按儲存）。
 */
@Composable
private fun VoicePicker(rate: Float) {
    val ctx = LocalContext.current
    val s = Graph.settings
    val scope = rememberCoroutineScope()
    val engines = remember { Graph.speaker.engines() }
    var engine by remember { mutableStateOf(s.ttsEngine) }
    var voice by remember { mutableStateOf(s.ttsVoice) }
    var options by remember { mutableStateOf<List<tw.hoonsor.voicehub.voice.VoiceOption>?>(null) }
    var playing by remember { mutableStateOf<String?>(null) }
    // 從系統設定下載語音回來時重新讀清單
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }
    LaunchedEffect(engine, refresh) {
        options = null
        options = Graph.speaker.voicesOf(engine)
    }
    var cloud by remember { mutableStateOf(s.cloudVoice) }
    val hasMinimax = s.minimaxKey != null
    fun choose(newEngine: String?, newVoice: String?) {
        engine = newEngine
        voice = newVoice
        cloud = false
        s.cloudVoice = false
        s.ttsEngine = newEngine
        s.ttsVoice = newVoice
        Graph.speaker.reload()
    }
    fun preview(name: String?) {
        playing = name ?: "default"
        scope.launch {
            Graph.speaker.preview(engine, name, "你好，我是語音總控。明天下午三點要交人事月報。", rate)
            playing = null
        }
    }

    Text("朗讀聲音", color = C.text, style = MaterialTheme.typography.bodyLarge)
    Text("選了立刻生效；按「試聽」聽聽看再決定。", color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 8.dp))
    if (engines.size > 1) {
        ChipRow(listOf("" to "系統預設引擎") + engines.map { it.name to it.label }, engine.orEmpty()) { picked ->
            choose(picked.ifBlank { null }, null)
        }
        Spacer(Modifier.height(8.dp))
    }
    VoiceRow(
        "MiniMax 雲端聲音",
        if (hasMinimax) "跟影片專案同一個聲音，比較自然；沒網路時自動改用下面選的內建聲音" else "要先在「AI 主力」填 MiniMax 的 API key 才能用",
        cloud && hasMinimax, playing == "cloud",
        onPick = { if (hasMinimax) { cloud = true; s.cloudVoice = true } },
        onPreview = {
            playing = "cloud"
            scope.launch {
                if (!Graph.speaker.speakCloud("你好，我是語音總控。明天下午三點要交人事月報。", rate)) {
                    android.widget.Toast.makeText(ctx, "MiniMax 聲音播不出來，請檢查網路或 API key", android.widget.Toast.LENGTH_SHORT).show()
                }
                playing = null
            }
        },
    )
    Text("內建聲音（不用網路）", color = C.muted, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp, bottom = 6.dp))
    VoiceRow("預設聲音", "使用這個引擎的台灣中文預設聲音", !cloud && voice == null, playing == "default", onPick = { choose(engine, null) }, onPreview = { preview(null) })
    when (val list = options) {
        null -> Text("讀取聲音清單中…", color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp))
        else -> {
            list.forEach { o ->
                VoiceRow(o.label, o.detail, !cloud && voice == o.info.name, playing == o.info.name, onPick = { choose(engine, o.info.name) }, onPreview = { preview(o.info.name) })
            }
            if (list.isEmpty()) {
                Text("這個引擎沒有中文聲音，或還沒下載語音資料。", color = C.warn, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp))
            }
            Text("想要更多聲音：到系統的「文字轉語音」安裝語音資料（Google 語音服務 › 安裝語音資料 › 中文（台灣））。", color = C.dim, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp, bottom = 6.dp))
            OutlineButton("開啟系統文字轉語音設定") {
                runCatching { ctx.startActivity(Intent("com.android.settings.TTS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { ctx.startActivity(Intent(SysSettings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
        }
    }
}

@Composable
private fun VoiceRow(label: String, detail: String, selected: Boolean, playing: Boolean, onPick: () -> Unit, onPreview: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(if (selected) C.surfaceHi else C.surface)
            .border(1.dp, if (selected) C.accent.copy(alpha = 0.7f) else C.border, RoundedCornerShape(12.dp))
            .clickable(onClick = onPick).padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(18.dp).clip(RoundedCornerShape(9.dp)).border(2.dp, if (selected) C.accent else C.dim, RoundedCornerShape(9.dp)),
            contentAlignment = Alignment.Center,
        ) { if (selected) Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(C.accent)) }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(label, color = if (selected) C.accent else C.text, style = MaterialTheme.typography.bodyLarge)
            Text(detail, color = C.muted, style = MaterialTheme.typography.labelMedium)
        }
        OutlineButton(if (playing) "播放中" else "試聽", icon = Glyph.Play, enabled = !playing, onClick = onPreview)
    }
    Spacer(Modifier.height(6.dp))
}

private suspend fun testChat(base: String, model: String, key: String?, onModels: (List<String>) -> Unit): Pair<String, Boolean> {
    if (key.isNullOrBlank()) return "尚未設定 API key" to false
    return try {
        val models = runCatching { LlmClient.listModels(base, key) }.getOrNull()
        models?.let(onModels)
        val modelNote = when {
            models == null -> "（此服務不支援列出模型）"
            models.isEmpty() -> ""
            model in models -> "（模型存在）"
            else -> "（警告：模型清單裡沒有 $model，可能已下架，請從清單選）"
        }
        val reply = LlmClient.chat(base, model, key, listOf(ChatMessage("user", "只回覆兩個字：正常")), maxTokens = 200)
        "成功：${reply.replace(Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL), "").trim().take(40)} $modelNote" to true
    } catch (e: AiException) {
        (e.message ?: "失敗") to false
    }
}

private suspend fun testGroq(s: Settings, onModels: (List<String>) -> Unit): Pair<String, Boolean> {
    val key = s.groqKey
    if (key.isNullOrBlank()) return "尚未設定 API key" to false
    return try {
        val models = LlmClient.listModels(s.groqBaseUrl, key)
        onModels(models)
        val problems = listOf(s.sttModel, s.fallbackModel).filter { it !in models }
        if (problems.isEmpty()) "成功：語音與備援模型都可用" to true
        else "key 正常，但找不到模型：${problems.joinToString()}（可能已下架，請按欄位下面的「從清單選」換一個，再按儲存）" to false
    } catch (e: AiException) {
        (e.message ?: "失敗") to false
    }
}
