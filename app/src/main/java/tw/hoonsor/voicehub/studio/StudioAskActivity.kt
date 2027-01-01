package tw.hoonsor.voicehub.studio

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import tw.hoonsor.log.HLog
import tw.hoonsor.voicehub.Graph
import tw.hoonsor.voicehub.bridge.SessionBridgeClient
import tw.hoonsor.voicehub.ui.Card
import tw.hoonsor.voicehub.ui.ChipFlow
import tw.hoonsor.voicehub.ui.Field
import tw.hoonsor.voicehub.ui.Glyph
import tw.hoonsor.voicehub.ui.OutlineButton
import tw.hoonsor.voicehub.ui.ResultText
import tw.hoonsor.voicehub.ui.theme.C
import tw.hoonsor.voicehub.ui.theme.VoiceHubTheme
import tw.hoonsor.voicehub.voice.Dictation
import tw.hoonsor.voicehub.widget.StudioWidgets

/**
 * 工坊小工具的「說需求」（F53）：選風格、用說的（或打字）、按送出 → 電腦 A 畫草稿，畫好發通知。
 * 打開就開始收音；聽到的只轉成文字，不會自動送出。只送「試做草稿」，正式製作（久、花額度）留在網頁上按。
 * 沒送成功時內容留著，關掉再打開也還在。
 */
class StudioAskActivity : ComponentActivity() {
    private enum class Voice { IDLE, LISTENING, WRITING }

    private lateinit var studio: Studio
    private val prefs by lazy { getSharedPreferences("studio_${studio.key}", MODE_PRIVATE) }
    private val dictation by lazy { Dictation(this) }
    private var listening: Job? = null

    private var text by mutableStateOf("")
    private var styles by mutableStateOf(emptyList<StudioModel.Style>())
    private var style by mutableStateOf<String?>(null)
    private var ratio by mutableStateOf(Ratio.LANDSCAPE)
    /** 正在看全部風格（風格很多的工坊才有） */
    private var browsing by mutableStateOf(false)
    private var query by mutableStateOf("")
    private var voice by mutableStateOf(Voice.IDLE)
    private var level by mutableFloatStateOf(0f)
    private var partial by mutableStateOf("")
    private var message by mutableStateOf("")
    private var bad by mutableStateOf(false)
    /** 打開時就連不上：跟語音、送出的訊息分開顯示，才不會被蓋掉 */
    private var offline by mutableStateOf("")
    private var sending by mutableStateOf(false)

    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) listen() else say("沒有麥克風權限，可以改用打字", true)
    }
    private val askNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) { send() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        studio = Studios.of(intent.getStringExtra(StudioWidgets.EXTRA_KEY)) ?: return finish()
        text = prefs.getString("ask_text", "").orEmpty()
        ratio = StudioModel.pickRatio(studio, prefs.getString("ask_ratio", null))
        show(StudioModel.parseStyles(SessionBridgeClient.Raw(200, prefs.getString("styles", "[]"))).orEmpty())
        setContent { VoiceHubTheme { Sheet() } }
        loadStyles()
        if (savedInstanceState == null && text.isBlank()) mic()
    }

    override fun onStop() {
        super.onStop()
        if (listening != null) stopListening() // 畫面不在就不收音
        prefs.edit().putString("ask_text", text).putString("ask_ratio", ratio.wire).putString("ask_style", style).apply()
    }

    private fun show(list: List<StudioModel.Style>) {
        styles = list
        style = StudioModel.pickStyle(list, style ?: prefs.getString("ask_style", null))
    }

    private fun loadStyles() = lifecycleScope.launch {
        val raw = StudioWidgets.client(studio).getRaw("/api/styles", "STYLES")
        val list = StudioModel.parseStyles(raw)
        if (list != null) {
            offline = ""
            show(list)
            prefs.edit().putString("styles", StudioModel.encodeStyles(list)).apply()
        } else {
            offline = "${StudioModel.whyFailed(raw) ?: "讀不到風格"}，現在送不出去。可以先說好，內容會留著。"
        }
    }

    private fun say(what: String, isBad: Boolean) { message = what; bad = isBad }

    // ---- 語音 ----

    private fun mic() {
        when {
            voice == Voice.LISTENING -> dictation.stop()
            voice == Voice.WRITING -> Unit
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED -> askMic.launch(Manifest.permission.RECORD_AUDIO)
            else -> listen()
        }
    }

    private fun listen() {
        voice = Voice.LISTENING
        partial = ""
        message = ""
        listening = lifecycleScope.launch {
            try {
                dictation.listen({ level = it }, { partial = it }, { voice = Voice.WRITING })
                    .onSuccess { text = StudioModel.append(text, it) }
                    .onFailure { say(it.message ?: "沒聽到聲音", true) }
            } finally {
                voice = Voice.IDLE
                level = 0f
                partial = ""
                listening = null
            }
        }
    }

    private fun stopListening() {
        dictation.stop()
        listening?.cancel()
    }

    // ---- 送出 ----

    private fun trySend() {
        when {
            sending -> Unit
            text.isBlank() -> say("先說你想做什麼${studio.noun}", true)
            style == null -> { say("還沒讀到風格，連上電腦 A 後再送", true); loadStyles() }
            // 做好要發通知：第一次先問權限，不給也照樣送
            Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED ->
                askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
            else -> send()
        }
    }

    private fun send() {
        val chosen = style ?: return
        if (sending) return
        stopListening()
        sending = true
        offline = ""
        say("正在送去電腦 A…", false)
        val body = StudioModel.draftBody(studio, chosen, text, ratio)
        val app = applicationContext
        // 用 appScope：送到一半關掉小卡，也要知道有沒有送成功、開始盯進度
        Graph.appScope.launch {
            val sent = StudioModel.onSent(studio, StudioWidgets.client(studio).postRaw("/api/drafts", body, "DRAFT"))
            HLog.i(StudioWidgets.TAG, "${studio.key} 送草稿：${if (sent.id != null) "成功" else "沒成功"}")
            sending = false
            if (sent.id == null) {
                say(sent.message, true)
                if (isFinishing || isDestroyed) Toast.makeText(app, sent.message, Toast.LENGTH_LONG).show()
                return@launch
            }
            text = ""
            prefs.edit().putString("ask_text", "").apply()
            StudioWidgets.watch(app, studio, sent.id)
            Toast.makeText(app, sent.message, Toast.LENGTH_LONG).show()
            // 小工具更新完才關：Android 15 起畫面一關，系統很快就擋網路
            StudioWidgets.refresh(app, studio, "剛送草稿") { runOnUiThread { finish() } }
        }
    }

    @Composable
    private fun Sheet() {
        Box(
            Modifier.fillMaxSize().background(C.bg.copy(alpha = .6f)).clickable(remember { MutableInteractionSource() }, null) { finish() },
            contentAlignment = Alignment.BottomCenter,
        ) {
            Column(Modifier.clickable(remember { MutableInteractionSource() }, null) {}.statusBarsPadding().navigationBarsPadding().imePadding().padding(12.dp)) {
                Card(Modifier.verticalScroll(rememberScrollState())) {
                    Text(studio.name, color = C.text, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(10.dp))
                    if (styles.isNotEmpty()) {
                        Text("風格", color = C.textSoft, style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.height(6.dp))
                        StylePicker()
                        styles.find { it.id == style }?.tagline?.takeIf { it.isNotEmpty() }?.let {
                            Text(it, color = C.muted, style = MaterialTheme.typography.bodyMedium, maxLines = 2, modifier = Modifier.padding(top = 6.dp))
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                    Field("想做什麼${studio.noun}", text, { text = it.take(StudioModel.MAX_PROMPT) }, minLines = 3, placeholder = studio.example)
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlineButton(
                            when (voice) { Voice.IDLE -> if (text.isBlank()) "用說的" else "繼續說"; Voice.LISTENING -> "說完了"; Voice.WRITING -> "轉成文字中…" },
                            icon = if (voice == Voice.LISTENING) Glyph.Stop else Glyph.Mic,
                            enabled = voice != Voice.WRITING && !sending,
                        ) { mic() }
                        if (voice == Voice.LISTENING) {
                            Box(Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(3.dp)).background(C.field)) {
                                Box(Modifier.fillMaxWidth(level.coerceIn(.02f, 1f)).height(6.dp).background(C.auroraTeal))
                            }
                        }
                    }
                    if (partial.isNotEmpty()) Text(partial, color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
                    Spacer(Modifier.height(12.dp))
                    if (studio.ratios.size > 1) ChipFlow(studio.ratios.map { it.wire to it.label }, ratio.wire) { ratio = StudioModel.pickRatio(studio, it) }
                    ResultText(offline, false)
                    ResultText(message, if (bad) false else null)
                    Text("會交給電腦上的 Claude 畫草稿，不要說個資或公務內容。", color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 10.dp))
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlineButton("取消") { finish() }
                        OutlineButton(if (sending) "傳送中…" else "送出草稿", primary = true, enabled = !sending && voice == Voice.IDLE) { trySend() }
                    }
                }
            }
        }
    }

    @Composable
    private fun StylePicker() {
        val quick = StudioModel.quickStyles(styles, style)
        if (!browsing) {
            val more = if (quick.size < styles.size) listOf(MORE to "全部 ${styles.size} 種…") else emptyList()
            ChipFlow(quick.map { it.id to it.name } + more, style.orEmpty()) { if (it == MORE) { query = ""; browsing = true } else style = it }
            return
        }
        Field("找風格", query, { query = it.take(20) }, placeholder = "名稱、特色或分類")
        Spacer(Modifier.height(8.dp))
        OutlineButton("收起") { browsing = false } // 放上面：風格上百種時不用捲到底
        val found = StudioModel.searchStyles(styles, query)
        if (found.isEmpty()) Text("找不到「$query」", color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
        found.forEach { (group, list) ->
            Spacer(Modifier.height(10.dp))
            if (group.isNotEmpty()) Text(group, color = C.muted, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(bottom = 4.dp))
            ChipFlow(list.map { it.id to it.name }, style.orEmpty()) { style = it; browsing = false }
        }
    }

    companion object {
        /** 跟風格代號不會重複：代號不含空白 */
        private const val MORE = "more styles"

        fun intent(ctx: Context, s: Studio): Intent =
            Intent(ctx, StudioAskActivity::class.java).putExtra(StudioWidgets.EXTRA_KEY, s.key).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
