package tw.hoonsor.voicehub.widget

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import tw.hoonsor.log.HLog
import tw.hoonsor.voicehub.Graph
import tw.hoonsor.voicehub.bridge.ClaudeLink
import tw.hoonsor.voicehub.bridge.SessionBridgeClient
import tw.hoonsor.voicehub.bridge.SessionJump
import tw.hoonsor.voicehub.ui.Glyph
import tw.hoonsor.voicehub.ui.JumpActivity
import tw.hoonsor.voicehub.ui.OutlineButton
import tw.hoonsor.voicehub.ui.theme.C
import tw.hoonsor.voicehub.ui.theme.VoiceHubTheme

/**
 * 桌面小工具按鈕點下去的跳板（F48）：半透明疊在桌面上，問電腦 A 拿這個對話的網址，拿到就交給 Claude App 然後自己關掉。
 * 開不了（沒開 Remote Control、連不到電腦 A…）就在桌面上跳出一張說明卡，不會默默沒反應。
 *
 * 跟跳轉畫面同一套判斷（[SessionJump.parseOpen]）：用暱稱問、比對 id，id 不同就不開。
 */
class JumpOpenActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(EXTRA_ID).orEmpty()
        val alias = intent.getStringExtra(EXTRA_ALIAS).orEmpty()
        if (id.isEmpty() || alias.isEmpty()) {
            finish()
            return
        }
        val item = SessionJump.Item(id = id, title = alias, aliases = listOf(alias))
        val client = SessionBridgeClient({ Graph.settings.bridgeBaseUrl }, onLog = { HLog.i("小工具", it) })

        setContent {
            VoiceHubTheme {
                var notice by remember { mutableStateOf<SessionJump.Notice?>(null) }
                var attempt by remember { mutableIntStateOf(0) }

                LaunchedEffect(attempt) {
                    notice = null
                    var r = SessionJump.parseOpen(client.getRaw(SessionJump.openPath(item), "WIDGET_OPEN"), id)
                    if (r is SessionJump.OpenResult.Pick) {
                        r = SessionJump.parseOpen(client.getRaw(SessionJump.pickPath(r.n), "WIDGET_PICK"), id, allowPick = false)
                    }
                    when (r) {
                        is SessionJump.OpenResult.Url -> when (ClaudeLink.open(this@JumpOpenActivity, r.url)) {
                            ClaudeLink.Opened.CLAUDE_APP -> {
                                HLog.i("小工具", "開啟：Claude App 接手")
                                finish()
                            }
                            ClaudeLink.Opened.OTHER -> {
                                HLog.w("小工具", "開啟：Claude App 沒接手，改由其他 APP")
                                finish()
                            }
                            ClaudeLink.Opened.FAILED -> {
                                HLog.w("小工具", "開啟：沒有 APP 能開")
                                notice = SessionJump.Notice(SessionJump.Failure.BAD_LINK, "手機上沒有 APP 能開這個網址", "請先安裝 Claude App 或瀏覽器。")
                            }
                        }
                        is SessionJump.OpenResult.Refused -> {
                            HLog.i("小工具", "開不了：${r.notice.failure}")
                            if (r.notice.failure == SessionJump.Failure.NO_REMOTE) JumpWidgets.onNoRemote(this@JumpOpenActivity, id)
                            notice = r.notice
                        }
                        is SessionJump.OpenResult.Pick -> Unit
                    }
                }

                val n = notice
                val still = remember { MutableInteractionSource() }
                Box(
                    Modifier.fillMaxSize()
                        // 點卡片以外的地方＝關掉（只在有說明卡時；等待中不擋）
                        .clickable(interactionSource = still, indication = null, enabled = n != null) { finish() }
                        .navigationBarsPadding().padding(16.dp),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    val shape = RoundedCornerShape(16.dp)
                    Column(
                        Modifier.fillMaxWidth().clip(shape).background(C.surfaceHi).border(1.5.dp, C.warn, shape)
                            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                            .padding(16.dp),
                    ) {
                        if (n == null) {
                            Text("正在打開「$alias」…", color = C.warn, style = MaterialTheme.typography.titleMedium)
                        } else {
                            Text("「$alias」：${n.title}", color = C.warn, style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                if (n.failure == SessionJump.Failure.NO_REMOTE) n.detail + "這顆按鈕先從小工具拿掉；在電腦上開好之後，按小工具右上角的重新整理就會再出現。" else n.detail,
                                color = C.text, style = MaterialTheme.typography.bodyMedium,
                            )
                            Spacer(Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (n.failure in RETRYABLE) OutlineButton("重試", icon = Glyph.Refresh) { attempt++ }
                                OutlineButton("看全部對話", icon = Glyph.Search) {
                                    startActivity(Intent(this@JumpOpenActivity, JumpActivity::class.java))
                                    finish()
                                }
                                OutlineButton("知道了") { finish() }
                            }
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val EXTRA_ID = "id"
        const val EXTRA_ALIAS = "alias"
        private val RETRYABLE = setOf(
            SessionJump.Failure.OFFLINE, SessionJump.Failure.FORBIDDEN, SessionJump.Failure.HTTP,
            SessionJump.Failure.BAD_RESPONSE, SessionJump.Failure.NOT_FOUND,
        )
    }
}
