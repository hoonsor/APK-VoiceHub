package tw.hoonsor.voicehub.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import tw.hoonsor.voicehub.command.CapsulePreview
import tw.hoonsor.voicehub.command.CapsuleStyle
import tw.hoonsor.voicehub.ui.theme.C
import kotlin.math.roundToInt

/**
 * 膠囊外觀（v0.38.1）：高度、寬度、字級、中間留空、位置都用滑桿調，拖動時膠囊馬上跟著變。
 * 倬 2026-12-14：自動算的大小幾版都不對，改成倬自己調、看結果。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CapsuleStyleSection() {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences(CapsuleStyle.PREFS, Context.MODE_PRIVATE) }
    var st by remember { mutableStateOf(CapsuleStyle.load(prefs)) }
    var previewOn by remember { mutableStateOf(CapsulePreview.showing) }

    // 拖曳膠囊時偏移是膠囊那邊寫的：聽設定變化，讓這裡的數字跟著動；離開設定頁收掉預覽膠囊
    DisposableEffect(Unit) {
        val l = SharedPreferences.OnSharedPreferenceChangeListener { p, _ -> st = CapsuleStyle.load(p) }
        prefs.registerOnSharedPreferenceChangeListener(l)
        onDispose {
            prefs.unregisterOnSharedPreferenceChangeListener(l)
            CapsulePreview.stop()
        }
    }

    fun update(n: CapsuleStyle) {
        st = n
        n.save(prefs)
        CapsulePreview.refresh()
    }

    Text("膠囊外觀", color = C.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
    Text(
        "先按「顯示預覽」（指令模式開著時直接調現在那顆），再拉滑桿，膠囊會馬上變。",
        color = C.muted, style = MaterialTheme.typography.bodyMedium,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
        if (!previewOn) {
            OutlineButton("顯示預覽") { CapsulePreview.start(ctx); previewOn = CapsulePreview.showing }
        } else {
            OutlineButton("待命") { CapsulePreview.idle() }
            OutlineButton("聽到聲音") { CapsulePreview.hearing() }
            OutlineButton("辨識中") { CapsulePreview.thinking() }
            OutlineButton("短結果") { CapsulePreview.shortResult() }
            OutlineButton("長結果") { CapsulePreview.longResult() }
        }
    }
    if (previewOn && !CapsulePreview.showing) {
        Text("預覽膠囊出不來：要開語音總控的無障礙服務，或允許「顯示在其他應用程式上層」。", color = C.warn, style = MaterialTheme.typography.bodyMedium)
    }

    StyleSlider("高度", "${st.heightDp} dp", st.heightDp.toFloat(), CapsuleStyle.HEIGHT_RANGE.first.toFloat()..CapsuleStyle.HEIGHT_RANGE.last.toFloat()) {
        update(st.copy(heightDp = it.roundToInt()))
    }
    StyleSlider("字級", "${"%.1f".format(st.textSp)} sp（狀態列約 11～12）", st.textSp, CapsuleStyle.TEXT_RANGE) {
        update(st.copy(textSp = (it * 2).roundToInt() / 2f))
    }
    StyleSlider(
        "待命時最短長度", if (st.minWidthDp == 0) "貼合內容" else "${st.minWidthDp} dp",
        st.minWidthDp.toFloat(), 0f..CapsuleStyle.MIN_WIDTH_RANGE.last.toFloat(),
    ) { update(st.copy(minWidthDp = it.roundToInt())) }
    StyleSlider(
        "顯示結果時最長", if (st.maxWidthDp == 0) "不限（螢幕兩側各留 14 dp）" else "${st.maxWidthDp} dp（超過的字會在膠囊裡捲動）",
        st.maxWidthDp.toFloat(), 0f..CapsuleStyle.MAX_WIDTH_RANGE.last.toFloat(),
    ) { update(st.copy(maxWidthDp = it.roundToInt())) }
    StyleSlider(
        "中間留給鏡頭孔的空隙", if (st.gapDp < 0) "自動（${CapsuleStylePreviewInfo.autoGap()} dp）" else "${st.gapDp} dp",
        st.gapDp.toFloat(), CapsuleStyle.GAP_RANGE.first.toFloat()..CapsuleStyle.GAP_RANGE.last.toFloat(),
    ) { update(st.copy(gapDp = it.roundToInt())) }
    StyleSlider("左右位置", "${st.dx} dp", st.dx.toFloat(), CapsuleStyle.DX_RANGE.first.toFloat()..CapsuleStyle.DX_RANGE.last.toFloat()) {
        update(st.copy(dx = it.roundToInt()))
    }
    StyleSlider("上下位置", "${st.dy} dp", st.dy.toFloat(), CapsuleStyle.DY_RANGE.first.toFloat()..CapsuleStyle.DY_RANGE.last.toFloat()) {
        update(st.copy(dy = it.roundToInt()))
    }
    ToggleRow("拖曳調整位置", "打開後直接用手指拖膠囊，放開就記住位置（輕點仍會展開卡片）；調好後關掉，避免平常誤拖", st.drag) {
        update(st.copy(drag = it))
    }
    OutlineButton("全部恢復預設") { update(CapsuleStyle()) }
}

/** 設定頁顯示「自動」空隙是多少 dp（膠囊最近一次算出的值；還沒顯示過就是 0） */
private object CapsuleStylePreviewInfo {
    fun autoGap(): Int = tw.hoonsor.voicehub.command.CommandCapsule.autoGapDp
}

@Composable
private fun StyleSlider(label: String, value: String, v: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Text("$label：$value", color = C.muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp))
    Slider(value = v.coerceIn(range), onValueChange = onChange, valueRange = range)
}
