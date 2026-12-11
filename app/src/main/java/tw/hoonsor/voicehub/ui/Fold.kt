package tw.hoonsor.voicehub.ui

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import tw.hoonsor.voicehub.ui.theme.C

/**
 * 折疊區塊的開合狀態（倬 2026-12-12：設定與說明太長，要拖很久才找到要改的項目）。
 *
 * - 一個畫面（[FoldSection] 的 screen）同時只展開一塊：打開另一塊時，原本那塊自動收起來，
 *   所以收合時整頁就是一張目錄，一眼看完。
 * - 開合狀態存在手機上，下次打開 APP 還是上次停的那一塊。
 */
object FoldStore {
    private const val PREFS = "ui_fold"
    private val open = mutableStateMapOf<String, String>()
    private var loaded = false

    private fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all.forEach { (k, v) -> if (v is String) open[k] = v }
    }

    fun isOpen(ctx: Context, screen: String, key: String): Boolean {
        load(ctx)
        return open[screen] == key
    }

    fun toggle(ctx: Context, screen: String, key: String) {
        load(ctx)
        val next = if (open[screen] == key) null else key
        if (next == null) open.remove(screen) else open[screen] = next
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            if (next == null) remove(screen) else putString(screen, next)
        }.apply()
    }
}

/**
 * 可折疊的區塊：標題列＋一行摘要（收合時也看得到目前狀態），點標題展開內容。
 * [content] 照原本的樣子放（通常是一張 Card）。
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun FoldSection(
    screen: String,
    key: String,
    title: String,
    summary: String = "",
    summaryColor: androidx.compose.ui.graphics.Color = C.muted,
    content: @Composable ColumnScope.() -> Unit,
) {
    val ctx = LocalContext.current
    val opened = FoldStore.isOpen(ctx, screen, key)
    val bring = remember { BringIntoViewRequester() }
    var justOpened by remember { mutableStateOf(false) }
    // 展開時上面那塊會同時收起來，標題可能跑出畫面：動畫結束後把標題捲回來
    LaunchedEffect(opened, justOpened) {
        if (opened && justOpened) {
            delay(320)
            bring.bringIntoView()
            justOpened = false
        }
    }
    Column(Modifier.fillMaxWidth().bringIntoViewRequester(bring)) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(if (opened) C.surfaceHi else C.surface)
                .border(1.dp, if (opened) C.borderHi else C.border, RoundedCornerShape(14.dp))
                .clickable {
                    justOpened = !opened
                    FoldStore.toggle(ctx, screen, key)
                }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, color = C.text, style = MaterialTheme.typography.titleMedium)
                if (summary.isNotBlank()) {
                    Text(summary, color = summaryColor, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Icon(Glyph.Chevron, null, tint = C.muted, modifier = Modifier.size(22.dp).rotate(if (opened) 180f else 0f))
        }
        AnimatedVisibility(opened, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(Modifier.fillMaxWidth().padding(top = 8.dp), content = content)
        }
    }
}

/**
 * 長的操作說明：平常只顯示一行「ⓘ 說明」，點了才展開（不存狀態，離開畫面就收回）。
 * [label] 可以換成更具體的字，例如「ColorOS 設定路徑」。
 */
@Composable
fun HelpText(text: String, modifier: Modifier = Modifier, label: String = "說明") {
    var open by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.clip(RoundedCornerShape(8.dp)).clickable { open = !open }.padding(vertical = 4.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("ⓘ $label", color = C.accent, style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.size(2.dp))
            Icon(Glyph.Chevron, null, tint = C.accent, modifier = Modifier.size(14.dp).rotate(if (open) 180f else 0f))
        }
        AnimatedVisibility(open, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Text(text, color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 2.dp, bottom = 4.dp))
        }
    }
}
