package tw.hoonsor.voicehub.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import tw.hoonsor.voicehub.panel.IconSearch
import tw.hoonsor.voicehub.panel.IconSpec
import tw.hoonsor.voicehub.panel.PanelIcons
import tw.hoonsor.voicehub.panel.PixelIcons
import tw.hoonsor.voicehub.ui.theme.C

/**
 * 按鈕面板的圖示預覽與挑選畫面。
 * 圖示都由 PanelIcons.render 畫（跟浮動面板同一套），預覽看到的就是面板上的樣子。
 */

/** 畫出一個圖示；在背景執行緒畫，有快取時第一幀就直接顯示 */
@Composable
fun IconPreview(spec: IconSpec, sizeDp: Int, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val sizePx = with(LocalDensity.current) { sizeDp.dp.roundToPx() }.coerceAtLeast(1)
    val bmp by produceState(initialValue = PanelIcons.peek(spec, sizePx), spec, sizePx) {
        value = withContext(Dispatchers.Default) { PanelIcons.render(ctx, spec, sizePx) }
    }
    Box(modifier.size(sizeDp.dp), contentAlignment = Alignment.Center) {
        bmp?.let {
            Image(
                bitmap = it.asImageBitmap(),
                contentDescription = null,
                filterQuality = FilterQuality.None,
                modifier = Modifier.size(sizeDp.dp),
            )
        }
    }
}

private enum class PickTab(val title: String) { BUILTIN("內建"), WEB("網路搜尋"), IMAGE("相簿圖片"), TEXT("文字") }

/** 預設顏色：null＝原色，其餘是單色上色（ARGB） */
private val PRESET_COLORS: List<Int?> = listOf(
    null,
    0xFFF5F5F2.toInt(), // 白
    0xFFE5484D.toInt(), // 紅
    0xFFF08C3C.toInt(), // 橘
    0xFFF7CB4D.toInt(), // 黃
    0xFF5CC46A.toInt(), // 綠
    0xFF5CD6E0.toInt(), // 青
    0xFF4D8FF0.toInt(), // 藍
    0xFF9A6BEA.toInt(), // 紫
    0xFFF27AA8.toInt(), // 粉紅
    0xFF8A90A0.toInt(), // 灰
)

/** 網路搜尋結果的預覽同時最多下載幾個 SVG */
private const val MAX_PARALLEL_DOWNLOADS = 4

/**
 * 圖示挑選對話框（大型 Dialog）。
 * 分頁：內建像素圖示／網路搜尋（Iconify）／相簿圖片（像素化）／文字。
 * 下方共用：顏色、像素化開關、大預覽、「使用這個圖示」「取消」。
 */
@Composable
fun IconPickerDialog(initial: IconSpec?, onDismiss: () -> Unit, onPick: (IconSpec) -> Unit) {
    val start = initial ?: IconSpec()
    var spec by remember { mutableStateOf(start) }
    var tab by remember {
        mutableStateOf(
            when (start.kind) {
                "iconify" -> PickTab.WEB
                "image" -> PickTab.IMAGE
                "text" -> PickTab.TEXT
                else -> PickTab.BUILTIN
            },
        )
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
                .fillMaxWidth(0.94f)
                .fillMaxSize(0.92f)
                .clip(RoundedCornerShape(20.dp))
                .background(C.bg)
                .border(1.dp, C.border, RoundedCornerShape(20.dp))
                .padding(16.dp)
                .imePadding(),
        ) {
            Text("選擇圖示", color = C.text, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(10.dp))
            // 分頁列
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(C.surface)
                    .border(1.dp, C.border, RoundedCornerShape(14.dp))
                    .padding(4.dp),
            ) {
                PickTab.entries.forEach { t ->
                    val sel = t == tab
                    Box(
                        Modifier
                            .weight(1f)
                            .height(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (sel) C.accent else Color.Transparent)
                            .clickable { tab = t },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(t.title, color = if (sel) C.onAccent else C.textSoft, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))

            // 分頁內容（佔剩下的空間）
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (tab) {
                    PickTab.BUILTIN -> BuiltinTab(spec) { spec = it }
                    PickTab.WEB -> WebTab(spec) { spec = it }
                    PickTab.IMAGE -> ImageTab(spec) { spec = it }
                    PickTab.TEXT -> TextTab(spec) { spec = it }
                }
            }

            Spacer(Modifier.height(10.dp))
            // 共用：預覽＋顏色＋像素化
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(88.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(C.surface)
                        .border(1.dp, C.borderHi, RoundedCornerShape(16.dp)),
                    contentAlignment = Alignment.Center,
                ) { IconPreview(spec, 64) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(describe(spec), color = C.textSoft, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(6.dp))
                    Text(if (spec.kind == "text") "底色" else "顏色", color = C.muted, style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.height(4.dp))
                    ColorRow(
                        selected = spec.color,
                        enabled = spec.kind != "image",
                        onSelect = { spec = spec.copy(color = it) },
                    )
                }
            }
            val pixelLocked = spec.kind == "image" || spec.kind == "builtin"
            ToggleRow(
                title = "像素化",
                desc = when (spec.kind) {
                    "image" -> "相簿圖片一律像素化"
                    "builtin" -> "內建圖示本身就是像素畫"
                    "text" -> "文字圖示不適用"
                    else -> "先縮成 24×24 再放大，做出像素風"
                },
                checked = if (pixelLocked) true else spec.pixelate,
                onChange = { if (!pixelLocked && spec.kind != "text") spec = spec.copy(pixelate = it) },
            )
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                OutlineButton("取消", onClick = onDismiss)
                Spacer(Modifier.width(10.dp))
                OutlineButton("使用這個圖示", primary = true, enabled = isUsable(spec)) {
                    onPick(if (spec.kind == "image") spec.copy(pixelate = true) else spec)
                }
            }
        }
    }
}

private fun isUsable(spec: IconSpec): Boolean = when (spec.kind) {
    "builtin" -> PixelIcons.grid(spec.ref) != null
    "iconify" -> spec.data.isNotBlank() && IconSearch.isValidId(spec.ref)
    "image" -> spec.data.isNotBlank()
    "text" -> spec.ref.isNotBlank()
    else -> false
}

private fun describe(spec: IconSpec): String = when (spec.kind) {
    "builtin" -> "內建：" + (PixelIcons.all.firstOrNull { it.first == spec.ref }?.second ?: spec.ref)
    "iconify" -> if (spec.data.isBlank()) "網路圖示：尚未選擇" else "網路圖示：${spec.ref}"
    "image" -> if (spec.data.isBlank()) "相簿圖片：尚未選擇" else "相簿圖片（已像素化）"
    "text" -> "文字：${spec.ref}"
    else -> spec.kind
}

@Composable
private fun ColorRow(selected: Int?, enabled: Boolean, onSelect: (Int?) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        PRESET_COLORS.forEach { c ->
            val sel = c == selected
            Box(
                Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(if (c == null) C.surfaceHi else Color(c))
                    .border(if (sel) 2.dp else 1.dp, if (sel) C.text else C.borderHi, CircleShape)
                    .clickable(enabled = enabled) { onSelect(c) },
                contentAlignment = Alignment.Center,
            ) {
                if (c == null) Text("原", color = if (enabled) C.textSoft else C.dim, fontSize = 11.sp)
            }
        }
    }
}

/** 格子：圖示＋小字 */
@Composable
private fun Cell(selected: Boolean, label: String, onClick: () -> Unit, content: @Composable () -> Unit) {
    Column(
        Modifier
            .padding(3.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) C.userBubble else C.surface)
            .border(1.dp, if (selected) C.accent else C.border, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { content() }
        Spacer(Modifier.height(4.dp))
        Text(label, color = C.muted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

// ── 內建 ──

@Composable
private fun BuiltinTab(spec: IconSpec, onChange: (IconSpec) -> Unit) {
    LazyVerticalGrid(columns = GridCells.Adaptive(72.dp), modifier = Modifier.fillMaxSize()) {
        items(PixelIcons.all, key = { it.first }) { (name, title) ->
            val sel = spec.kind == "builtin" && spec.ref == name
            Cell(sel, title, onClick = { onChange(IconSpec(kind = "builtin", ref = name, color = spec.color, pixelate = true)) }) {
                IconPreview(IconSpec(kind = "builtin", ref = name, color = spec.color), 40)
            }
        }
    }
}

// ── 網路搜尋 ──

@Composable
private fun WebTab(spec: IconSpec, onChange: (IconSpec) -> Unit) {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var pixelOnly by remember { mutableStateOf(true) }
    var results by remember { mutableStateOf<List<String>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    // 預覽用的 SVG 快取（id → SVG；下載失敗存空字串，不再重試）
    val svgCache = remember { mutableStateMapOf<String, String>() }
    val gate = remember { Semaphore(MAX_PARALLEL_DOWNLOADS) }

    fun doSearch() {
        if (query.isBlank() || loading) return
        loading = true
        message = ""
        scope.launch {
            val r = IconSearch.search(query, pixelOnly)
            results = r
            message = if (r.isEmpty()) "找不到圖示，或網路連不上。可以換個英文關鍵字（例如 ball、light、music），或關掉「只找像素風」。" else ""
            loading = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.Bottom) {
            Field("關鍵字（英文效果較好）", query, { query = it }, Modifier.weight(1f), placeholder = "例如 pokeball、flashlight")
            Spacer(Modifier.width(8.dp))
            OutlineButton(if (loading) "搜尋中" else "搜尋", primary = true, enabled = !loading && query.isNotBlank()) { doSearch() }
        }
        Text(
            "搜尋關鍵字會送到 Iconify（api.iconify.design）",
            color = C.dim, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp),
        )
        ToggleRow("只找像素風", "限定 pixelarticons、picon 等像素圖示集", pixelOnly) {
            pixelOnly = it
            if (results.isNotEmpty() || message.isNotEmpty()) doSearch()
        }
        if (message.isNotEmpty()) Text(message, color = C.warn, style = MaterialTheme.typography.bodyMedium)
        if (loading) {
            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = C.accent, modifier = Modifier.size(28.dp))
            }
        }
        LazyVerticalGrid(columns = GridCells.Adaptive(72.dp), modifier = Modifier.weight(1f).fillMaxWidth()) {
            items(results, key = { it }) { id ->
                val svg = svgCache[id]
                LaunchedEffect(id) {
                    if (svgCache[id] == null) {
                        val s = gate.withPermit { IconSearch.svg(id) }
                        svgCache[id] = s ?: ""
                    }
                }
                val sel = spec.kind == "iconify" && spec.ref == id
                Cell(sel, id.substringAfter(':'), onClick = {
                    val ready = svgCache[id]
                    if (!ready.isNullOrBlank()) {
                        onChange(IconSpec(kind = "iconify", ref = id, data = ready, color = spec.color, pixelate = spec.pixelate))
                    } else {
                        scope.launch {
                            val s = IconSearch.svg(id)
                            if (s != null) {
                                svgCache[id] = s
                                onChange(IconSpec(kind = "iconify", ref = id, data = s, color = spec.color, pixelate = spec.pixelate))
                            } else {
                                message = "下載 $id 失敗，請稍後再試。"
                            }
                        }
                    }
                }) {
                    when {
                        svg == null -> CircularProgressIndicator(color = C.dim, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                        svg.isEmpty() -> Text("✕", color = C.danger, fontSize = 14.sp)
                        else -> IconPreview(
                            IconSpec(kind = "iconify", ref = id, data = svg, color = spec.color, pixelate = spec.pixelate),
                            40,
                        )
                    }
                }
            }
        }
    }
}

// ── 相簿圖片 ──

@Composable
private fun ImageTab(spec: IconSpec, onChange: (IconSpec) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var cells by remember { mutableStateOf(24) }
    var source by remember { mutableStateOf<Bitmap?>(null) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    fun apply(src: Bitmap, n: Int) {
        scope.launch {
            busy = true
            val data = withContext(Dispatchers.Default) { runCatching { PanelIcons.pixelateImage(src, n) }.getOrNull() }
            busy = false
            if (data == null) message = "圖片處理失敗。" else {
                message = ""
                onChange(IconSpec(kind = "image", ref = "image", data = data, color = null, pixelate = true))
            }
        }
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            val bmp = withContext(Dispatchers.IO) { loadScaled(ctx, uri, 512) }
            busy = false
            if (bmp == null) message = "讀不到這張圖片。" else {
                source = bmp
                apply(bmp, cells)
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Text(
            "從相簿選一張圖，會裁成正方形再縮成小方格，做成像素風圖示。圖片只存在這台手機的設定裡，不會上傳。",
            color = C.muted, style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(10.dp))
        OutlineButton(if (busy) "處理中…" else "從相簿選圖片", primary = true, enabled = !busy) {
            launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        Spacer(Modifier.height(12.dp))
        Text("方格數（越小越像素）", color = C.muted, style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(16, 24, 32).forEach { n ->
                val sel = n == cells
                Box(
                    Modifier
                        .height(34.dp)
                        .clip(RoundedCornerShape(17.dp))
                        .background(if (sel) C.accent else C.surfaceHi)
                        .border(1.dp, if (sel) C.accent else C.borderHi, RoundedCornerShape(17.dp))
                        .clickable {
                            cells = n
                            source?.let { apply(it, n) }
                        }
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center,
                ) { Text("$n×$n", color = if (sel) C.onAccent else C.text, style = MaterialTheme.typography.labelLarge) }
            }
        }
        if (source == null && spec.kind == "image" && spec.data.isNotBlank()) {
            Text("目前使用之前選的圖片；要換圖請重新選。", color = C.dim, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 10.dp))
        }
        if (message.isNotEmpty()) Text(message, color = C.warn, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 10.dp))
    }
}

/** 讀相簿圖片，先用 inSampleSize 縮到長邊約 maxSide，避免大照片吃光記憶體 */
private fun loadScaled(ctx: Context, uri: Uri, maxSide: Int): Bitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
}.getOrNull()

// ── 文字 ──

@Composable
private fun TextTab(spec: IconSpec, onChange: (IconSpec) -> Unit) {
    var text by remember { mutableStateOf(if (spec.kind == "text") spec.ref else "") }
    LaunchedEffect(Unit) {
        if (spec.kind != "text") onChange(IconSpec(kind = "text", ref = text.ifBlank { "燈" }, color = spec.color, pixelate = false))
        if (text.isBlank()) text = "燈"
    }
    Column(Modifier.fillMaxSize()) {
        Text("沒有適合的圖時，用 1～2 個字當圖示（例如「燈」「播」「OK」）。", color = C.muted, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(10.dp))
        Field("顯示的字（最多 2 個字）", text, { v ->
            val t = v.trim()
            val cut = if (t.codePointCount(0, t.length) <= 2) t else t.substring(0, t.offsetByCodePoints(0, 2))
            text = cut
            if (cut.isNotBlank()) onChange(IconSpec(kind = "text", ref = cut, color = spec.color, pixelate = false))
        })
    }
}
