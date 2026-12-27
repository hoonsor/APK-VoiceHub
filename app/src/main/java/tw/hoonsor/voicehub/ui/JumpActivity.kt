package tw.hoonsor.voicehub.ui

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import tw.hoonsor.log.HLog
import tw.hoonsor.voicehub.Graph
import tw.hoonsor.voicehub.bridge.ClaudeLink
import tw.hoonsor.voicehub.bridge.SessionBridgeClient
import tw.hoonsor.voicehub.bridge.SessionJump
import tw.hoonsor.voicehub.ui.theme.C
import tw.hoonsor.voicehub.widget.JumpWidgetProvider
import tw.hoonsor.voicehub.widget.JumpWidgets
import tw.hoonsor.voicehub.ui.theme.VoiceHubTheme

/**
 * 對話跳轉（F47）：輸入暱稱或關鍵字，即時篩選電腦 A 的語音清單，點一筆就在手機上打開那個 Claude 對話。
 * 清單來自語音總機 GET /voice-list，點了才問 GET /sessions/open 拿網址（純邏輯在 bridge/SessionJump）。
 *
 * 獨立 Activity：之後桌面小工具的搜尋列按鈕也開這一個畫面（docs/SESSION_JUMP.md 步驟 2）。
 * 配色不靠藍色分辨狀態（倬的螢幕開很強的抗藍光）：重點用琥珀色，狀態一律寫成字。
 */
class JumpActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        setContent {
            VoiceHubTheme {
                JumpScreen(
                    onClose = { finish() },
                    onSettings = { startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_SETTINGS)) },
                    onOpened = { finish() },
                )
            }
        }
    }
}

/** 重點色：琥珀（抗藍光下仍然清楚） */
private val Hi get() = C.warn

@Composable
private fun JumpScreen(onClose: () -> Unit, onSettings: () -> Unit, onOpened: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = remember {
        SessionBridgeClient({ Graph.settings.bridgeBaseUrl }, onLog = { HLog.i("跳轉", it) })
    }
    var query by rememberSaveable { mutableStateOf("") }
    var items by remember { mutableStateOf<List<SessionJump.Item>?>(null) }
    var starredOutside by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<SessionJump.Notice?>(null) }
    /** 正在開的那一筆的 id */
    var opening by remember { mutableStateOf<String?>(null) }
    /** 這次開畫面以來，問過電腦確定開不了的對話 */
    var refused by remember { mutableStateOf(setOf<String>()) }
    val focus = remember { FocusRequester() }

    fun load() {
        if (loading) return
        loading = true
        scope.launch {
            when (val r = SessionJump.parseList(client.getRaw("/voice-list", "LIST"))) {
                is SessionJump.ListResult.Ok -> {
                    items = r.items
                    starredOutside = r.starredOutside
                    refused = emptySet()
                    notice = null
                    // 桌面小工具（F48）跟著用這份清單，不另外連線
                    JumpWidgets.onListLoaded(ctx, r.items)
                }
                is SessionJump.ListResult.Failed -> notice = r.notice
            }
            loading = false
        }
    }

    fun open(item: SessionJump.Item) {
        if (opening != null) return
        opening = item.id
        notice = null
        scope.launch {
            var r = SessionJump.parseOpen(client.getRaw(SessionJump.openPath(item), "OPEN_SESSION"), item.id)
            if (r is SessionJump.OpenResult.Pick) {
                r = SessionJump.parseOpen(client.getRaw(SessionJump.pickPath(r.n), "PICK"), item.id, allowPick = false)
            }
            opening = null
            when (r) {
                is SessionJump.OpenResult.Url -> when (ClaudeLink.open(ctx, r.url)) {
                    ClaudeLink.Opened.CLAUDE_APP -> {
                        HLog.i("跳轉", "開啟：Claude App 接手")
                        onOpened()
                    }
                    ClaudeLink.Opened.OTHER -> {
                        HLog.w("跳轉", "開啟：Claude App 沒接手，改由其他 APP")
                        notice = SessionJump.Notice(
                            SessionJump.Failure.BAD_LINK,
                            "Claude App 沒有接手，已改用瀏覽器開",
                            "手機上沒有裝 Claude App，或它不處理這種網址。裝好並登入同一個帳號後再試。",
                        )
                    }
                    ClaudeLink.Opened.FAILED -> {
                        HLog.w("跳轉", "開啟：沒有 APP 能開")
                        notice = SessionJump.Notice(SessionJump.Failure.BAD_LINK, "手機上沒有 APP 能開這個網址", "請先安裝 Claude App 或瀏覽器。")
                    }
                }
                is SessionJump.OpenResult.Refused -> {
                    HLog.i("跳轉", "開不了：${r.notice.failure}")
                    if (r.notice.failure == SessionJump.Failure.NO_REMOTE) refused = refused + item.id
                    notice = r.notice
                }
                is SessionJump.OpenResult.Pick -> Unit
            }
        }
    }

    LaunchedEffect(Unit) {
        load()
        runCatching { focus.requestFocus() }
    }

    val canPinWidget = remember(items) {
        runCatching { AppWidgetManager.getInstance(ctx).isRequestPinAppWidgetSupported }.getOrDefault(false) && !JumpWidgets.hasWidgets(ctx)
    }
    val rows = remember(items, query) { SessionJump.filter(items.orEmpty(), query) }
    val nowSec = remember(items) { System.currentTimeMillis() / 1000 }

    Column(Modifier.fillMaxSize().background(C.bg).statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("對話跳轉", style = MaterialTheme.typography.titleLarge, color = C.text)
                Text("電腦 A 的語音清單", style = MaterialTheme.typography.labelMedium, color = C.textSoft)
            }
            OutlineButton(if (loading) "讀取中" else "重新整理", icon = Glyph.Refresh, enabled = !loading) { load() }
            Spacer(Modifier.width(8.dp))
            OutlineButton("關閉", icon = Glyph.Close) { onClose() }
        }

        // 搜尋框：一進來就聚焦、叫出鍵盤；按鍵盤的「前往」開第一筆
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(14.dp)).background(C.field)
                .border(1.5.dp, Hi, RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Glyph.Search, null, tint = Hi, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) Text("輸入暱稱或關鍵字", color = C.muted, fontSize = 18.sp)
                BasicTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        // 上一次「開不了」的說明是針對那一筆的，開始找別的就收掉；連線問題的說明留著
                        if (notice?.failure in OPEN_ONLY) notice = null
                    },
                    textStyle = TextStyle(color = C.text, fontSize = 18.sp),
                    cursorBrush = SolidColor(Hi),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { rows.firstOrNull()?.let { open(it.item) } }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            }
            if (query.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                Icon(Glyph.Cross, "清除", tint = C.textSoft, modifier = Modifier.size(28.dp).clip(RoundedCornerShape(14.dp)).clickable { query = "" }.padding(4.dp))
            }
        }

        notice?.let { n ->
            NoticeCard(
                n,
                onRetry = if (n.failure in RETRYABLE) ({ load() }) else null,
                onSettings = if (n.failure == SessionJump.Failure.BAD_SETTING || n.failure == SessionJump.Failure.OFFLINE) onSettings else null,
                onDismiss = { notice = null },
            )
        }

        val list = items
        when {
            list == null && loading -> Hint("正在讀取電腦 A 的語音清單…")
            list == null -> Hint(if (notice == null) "還沒有清單。" else "還沒有清單，處理上面的問題後按「重試」。")
            list.isEmpty() -> Hint("語音清單是空的。\n在電腦上替對話取暱稱，或對語音總控說「把某某加進語音清單」，這裡就會出現。")
            else -> {
                Text(
                    if (query.isBlank()) SessionJump.summary(list) else "符合 ${rows.size} 個（共 ${list.size} 個）",
                    color = C.textSoft, style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 4.dp),
                )
                if (rows.isEmpty()) {
                    Hint("沒有符合「${query.trim()}」的對話。\n這裡只找語音清單裡的 ${list.size} 個對話；暱稱、標題、專案名稱都會比對。")
                } else {
                    LazyColumn(
                        Modifier.fillMaxWidth().weight(1f),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(rows, key = { _, r -> r.item.id }) { i, r ->
                            JumpRow(
                                r.item,
                                first = i == 0 && query.isNotBlank(),
                                blocked = r.item.unreachable || r.item.id in refused,
                                busy = opening == r.item.id,
                                nowSec = nowSec,
                            ) { open(r.item) }
                        }
                        // 桌面上還沒有小工具時，給一顆「加到桌面」（桌面 APP 支援才顯示；不支援就照說明書從桌面長按加）
                        if (query.isBlank() && canPinWidget) {
                            item(key = "pin") {
                                OutlineButton("把暱稱按鈕加到桌面", modifier = Modifier.padding(top = 4.dp)) {
                                    val mgr = AppWidgetManager.getInstance(ctx)
                                    runCatching { mgr.requestPinAppWidget(ComponentName(ctx, JumpWidgetProvider::class.java), null, null) }
                                    HLog.i("跳轉", "要求把小工具加到桌面")
                                }
                            }
                        }
                        if (starredOutside > 0 && query.isBlank()) {
                            item(key = "outside") {
                                Text(
                                    "另外有 $starredOutside 個對話只在電腦上釘選、沒有加進語音清單，這裡不會列出。要用就替它取暱稱或加進語音清單。",
                                    color = C.muted, style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private val RETRYABLE = setOf(
    SessionJump.Failure.OFFLINE, SessionJump.Failure.FORBIDDEN, SessionJump.Failure.HTTP,
    SessionJump.Failure.BAD_RESPONSE, SessionJump.Failure.BAD_SETTING, SessionJump.Failure.NOT_FOUND,
)

/** 只跟「剛剛點的那一筆」有關的說明 */
private val OPEN_ONLY = setOf(
    SessionJump.Failure.NO_REMOTE, SessionJump.Failure.AMBIGUOUS, SessionJump.Failure.WRONG_SESSION,
    SessionJump.Failure.BAD_LINK, SessionJump.Failure.NOT_FOUND,
)

@Composable
private fun Hint(text: String) {
    Text(text, color = C.textSoft, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp))
}

@Composable
private fun NoticeCard(n: SessionJump.Notice, onRetry: (() -> Unit)?, onSettings: (() -> Unit)?, onDismiss: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp)
            .clip(RoundedCornerShape(14.dp)).background(C.surfaceHi)
            .border(1.5.dp, Hi, RoundedCornerShape(14.dp))
            .padding(14.dp),
    ) {
        Text(n.title, color = Hi, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text(n.detail, color = C.text, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (onRetry != null) OutlineButton("重試", icon = Glyph.Refresh, onClick = onRetry)
            if (onSettings != null) OutlineButton("到設定", icon = Glyph.Gear, onClick = onSettings)
            OutlineButton("知道了", onClick = onDismiss)
        }
    }
}

@Composable
private fun JumpRow(item: SessionJump.Item, first: Boolean, blocked: Boolean, busy: Boolean, nowSec: Long, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape)
            .background(if (first) C.surfaceHi else C.surface)
            .border(if (first) 1.5.dp else 1.dp, if (first) Hi else C.border, shape)
            .clickable(onClick = onClick)
            .padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            if (item.aliases.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    item.aliases.take(3).forEach { a ->
                        Text(
                            a, color = if (blocked) C.textSoft else Hi, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).border(1.dp, if (blocked) C.borderHi else Hi, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                    if (item.aliases.size > 3) Text("+${item.aliases.size - 3}", color = C.textSoft, style = MaterialTheme.typography.labelMedium)
                }
                Spacer(Modifier.height(6.dp))
            }
            Text(item.title, color = if (blocked) C.textSoft else C.text, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(3.dp))
            val meta = listOfNotNull(
                item.project.takeIf { it.isNotBlank() },
                "釘選".takeIf { item.starred },
                SessionJump.statusLabel(item.status).takeIf { it.isNotBlank() },
                SessionJump.ago(nowSec, item.lastActivity).takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            Text(meta, color = C.textSoft, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        when {
            busy -> Text("開啟中…", color = Hi, style = MaterialTheme.typography.labelLarge)
            blocked -> Text(
                "手機開不了", color = C.textSoft, style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).border(1.dp, C.borderHi, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
            )
            else -> Icon(Glyph.Chevron, "開啟", tint = if (first) Hi else C.textSoft, modifier = Modifier.size(22.dp).rotate(-90f))
        }
    }
}
