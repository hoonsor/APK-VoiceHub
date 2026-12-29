package tw.hoonsor.voicehub.share

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import tw.hoonsor.log.HLog
import tw.hoonsor.voicehub.Graph
import tw.hoonsor.voicehub.ui.Card
import tw.hoonsor.voicehub.ui.theme.C
import tw.hoonsor.voicehub.ui.theme.VoiceHubTheme
import tw.hoonsor.voicehub.widget.RadarWidgets

/**
 * 系統分享選單的入口「轉成 Podcast（NotebookLM）」（F52）：選了就直接送出，結果用提示訊息說。
 * 只收 YouTube；電腦 A 排進新知雷達的 NotebookLM 流程，做好後出現在 SoundFlow 的 Podcast。
 * 跟 SoundFlow 自己的分享入口不同：那個是抽影片原音，這個是 NotebookLM 用中文講解內容。
 *
 * 送出期間要留著小卡片：Android 15 起畫面一關，系統幾秒內就擋掉網路，電腦回得慢會送不出去（2026-12-29 模擬器實測）。
 * 點一下或按返回可以先關掉，沒送完的會留著之後補送。
 */
class PodcastShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = applicationContext
        val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        val url = ShareText.firstUrl(text)
        if (savedInstanceState != null || url == null || !ShareText.isYouTube(url)) {
            if (savedInstanceState == null) Toast.makeText(app, "只有 YouTube 影片可以轉成 Podcast", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        setContent {
            VoiceHubTheme {
                Box(
                    Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) { finish() }.navigationBarsPadding().padding(12.dp),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Card {
                        Text("正在送去電腦 A 轉 Podcast…", color = C.text, style = MaterialTheme.typography.titleMedium)
                        Text("點一下可以先關掉，沒送完的之後會補送。", color = C.muted, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        val title = ShareText.title(intent.getStringExtra(Intent.EXTRA_SUBJECT)?.ifBlank { null } ?: text)
        Graph.appScope.launch {
            val msg = runCatching { Graph.references.sendPodcast(url, title) }.getOrElse {
                HLog.w("分享", "轉 Podcast 出錯 ${it.javaClass.simpleName}")
                "沒有送出，請再分享一次"
            }
            Toast.makeText(app, msg, Toast.LENGTH_LONG).show()
            RadarWidgets.refresh(app, "剛分享 Podcast") { runOnUiThread { finish() } }
        }
    }
}
