package tw.hoonsor.voicehub.bridge

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * 打開電腦 A 回的 Claude 對話網址（https://claude.ai/code/session_…）。
 * 先指定 Claude App（com.anthropic.claude）接手；沒裝或它不處理這個網址，就交給一般 ACTION_VIEW（通常是瀏覽器）。
 * 語音「打開〈X〉視窗」（Orchestrator）與對話跳轉畫面（ui/JumpActivity）共用。
 *
 * 未實機確認：Claude App 接手後會不會直接停在那個對話（見 docs/SESSION_JUMP.md 第 2 節）。
 */
object ClaudeLink {
    const val PACKAGE = "com.anthropic.claude"

    /** CLAUDE_APP＝Claude App 接手；OTHER＝Claude App 沒接手，改由系統選的 APP（通常是瀏覽器）開；FAILED＝都開不了 */
    enum class Opened { CLAUDE_APP, OTHER, FAILED }

    fun open(context: Context, url: String): Opened {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return Opened.FAILED
        fun view() = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(view().setPackage(PACKAGE)) }.isSuccess) return Opened.CLAUDE_APP
        return if (runCatching { context.startActivity(view()) }.isSuccess) Opened.OTHER else Opened.FAILED
    }
}
