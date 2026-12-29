package tw.hoonsor.voicehub.share

import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tw.hoonsor.log.HLog
import tw.hoonsor.voicehub.R

/** 剪貼簿內容能不能拿來分享（純邏輯，ClipLinkTest） */
sealed interface ClipLink {
    data class Found(val url: String) : ClipLink

    /** [reason] 只用在 Log（不含剪貼簿內容），[toast] 給倬看 */
    enum class None(val reason: String, val toast: String) : ClipLink {
        EMPTY("空的", "剪貼簿是空的。先在社群 APP 按「複製連結」，再點一次"),
        SENSITIVE("敏感內容", "剛複製的是密碼之類的敏感內容，所以沒有讀取。請重新複製要分享的網址"),
        NO_URL("沒有網址", "剛複製的內容裡沒有網址。先在社群 APP 按「複製連結」，再點一次"),
    }

    companion object {
        /** 只取第一個網址，其他複製到的文字一律不帶走 */
        fun pick(sensitive: Boolean, texts: List<String?>): ClipLink {
            if (sensitive) return None.SENSITIVE
            if (texts.all { it.isNullOrBlank() }) return None.EMPTY
            return texts.firstNotNullOfOrNull { ShareText.firstUrl(it) }?.let(::Found) ?: None.NO_URL
        }
    }
}

/** 快速設定磚「分享剛複製的網址」（F50）：給只能複製連結、不能按分享的社群 APP 用 */
class ClipShareTileService : TileService() {
    override fun onClick() {
        super.onClick()
        // CLEAR_TASK：上次的分享畫面還留在背景時要重開，不然只會把舊網址那一頁帶回來
        val intent = Intent(this, ClipShareActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 5, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
            )
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        /** 請系統把磚加進通知列；結果文字交給 [onResult] 顯示 */
        fun requestAdd(context: Context, onResult: (String) -> Unit) {
            val label = context.getString(R.string.clip_tile_label)
            if (Build.VERSION.SDK_INT >= 33) {
                context.getSystemService(StatusBarManager::class.java).requestAddTileService(
                    ComponentName(context, ClipShareTileService::class.java), label,
                    Icon.createWithResource(context, R.drawable.ic_tile_clip), context.mainExecutor,
                ) { code -> onResult(if (code in 1..2) "已加入（或原本就有）" else "沒有加入（代碼 $code）。也可以下拉通知列 › 編輯，把「$label」拖進去") }
            } else {
                onResult("請下拉通知列 › 編輯 › 把「$label」拖進去")
            }
        }
    }
}

/**
 * 磚的透明跳板：Android 10 起只有取得焦點的畫面能讀剪貼簿，所以等拿到焦點才讀，
 * 抓到網址就用跟系統分享一樣的內容開 [ShareActivity]（由倬按「送出」），抓不到就說明原因後關掉。
 * manifest 設 exported=false：其他 APP 不能叫它讀剪貼簿；[ShareActivity] 本身不讀剪貼簿。
 */
class ClipShareActivity : ComponentActivity() {
    private var started = false

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || started) return
        started = true
        lifecycleScope.launch {
            var link = read()
            if (link == ClipLink.None.EMPTY) {
                // 剛拿到焦點的瞬間，系統可能還沒放行而回傳空的：等一下再讀一次
                delay(200)
                link = read()
            }
            open(link)
        }
    }

    private fun read(): ClipLink = runCatching {
        val board = getSystemService(ClipboardManager::class.java)
        // 先只看描述裡的敏感標記，有標記就不讀內容。常數 Android 13 才公開，字串在舊版也有 APP 會標
        val sensitive = board.primaryClipDescription?.extras?.getBoolean(EXTRA_IS_SENSITIVE, false) == true
        ClipLink.pick(sensitive, if (sensitive) emptyList() else board.primaryClip?.let(::texts).orEmpty())
    }.getOrElse {
        HLog.w(TAG, "讀剪貼簿失敗：" + it.javaClass.simpleName)
        ClipLink.None.EMPTY
    }

    /** 不用 coerceToText：那會去開別的 APP 的 content:// 檔案 */
    private fun texts(clip: ClipData): List<String?> = (0 until clip.itemCount).flatMap { i ->
        val item = clip.getItemAt(i)
        listOf(item.text?.toString(), item.uri?.toString())
    }

    private fun open(link: ClipLink) {
        when (link) {
            is ClipLink.Found -> {
                HLog.i(TAG, "剪貼簿有網址，開分享畫面")
                startActivity(
                    Intent(this, ShareActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, link.url),
                )
            }
            is ClipLink.None -> {
                HLog.i(TAG, "剪貼簿不能分享：" + link.reason)
                Toast.makeText(applicationContext, link.toast, Toast.LENGTH_LONG).show()
            }
        }
        finish()
    }

    private companion object {
        const val TAG = "ClipShare"
        const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"
    }
}
