package tw.hoonsor.voicehub.command

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import tw.hoonsor.voicehub.Graph
import tw.hoonsor.voicehub.assistant.AssistantLauncher
import tw.hoonsor.voicehub.assistant.VolumeGestureService
import tw.hoonsor.voicehub.ui.MainActivity

/**
 * 指令模式（F32）：開啟後畫面上方出現包住鏡頭孔的膠囊（v0.34.0 前是浮動小圓點），背景一直收音；只執行明確、安全可復原的指令，不出聲，
 * 結果用圓點顏色表示。開關：快速設定磚、設定頁、Agent API（command_mode_on／off／toggle，給手指鍵盤綁）。
 *
 * 麥克風前台服務必須從前景啟動（Android 14 起背景啟動拿不到麥克風），
 * 所以「開啟」一律經過透明跳板畫面 [CommandToggleActivity]；關閉直接停服務。
 */
object CommandMode {
    private val _on = MutableStateFlow(false)
    /** 服務是否在跑（設定頁、快速設定磚顯示用） */
    val on: StateFlow<Boolean> = _on.asStateFlow()

    private val _status = MutableStateFlow("未開啟")
    val status: StateFlow<String> = _status.asStateFlow()

    /** 對話畫面開著時讓出麥克風（AssistantActivity 的 onResume／onPause 呼叫） */
    @Volatile var assistantOpen = false
        private set

    /** 對話畫面上次離開的時間（elapsedRealtime 毫秒），0＝沒開過；[CommandCue] 用來避免跟對話重複唸 */
    @Volatile var assistantClosedAt = 0L
        private set

    internal fun setOn(v: Boolean) {
        _on.value = v
        _status.value = if (v) "聆聽中" else "未開啟"
    }

    internal fun setStatus(s: String) { _status.value = s }

    fun log(msg: String) {
        VolumeGestureService.log("[指令模式] $msg")
        android.util.Log.i("CommandMode", msg)
    }

    fun assistantOpened() {
        assistantOpen = true
        CommandService.instance?.refresh()
    }

    fun assistantClosed() {
        assistantOpen = false
        assistantClosedAt = android.os.SystemClock.elapsedRealtime()
        CommandService.instance?.refresh()
    }

    /** 從前景（設定頁、跳板畫面）開啟 */
    fun startForeground(ctx: Context) {
        Graph.settings.commandOn = true
        ctx.startForegroundService(Intent(ctx, CommandService::class.java))
    }

    fun stop(ctx: Context) {
        Graph.settings.commandOn = false
        CommandService.instance?.stopMode() ?: setOn(false)
        TileService.requestListeningState(ctx, ComponentName(ctx, CommandTileService::class.java))
    }

    /** 從背景（Agent API、手指鍵盤）開啟：經過跳板畫面；回傳用了哪個通道，開不了回傳 null */
    fun requestOn(ctx: Context): String? {
        if (_on.value) return "已經開著"
        val i = Intent(ctx, CommandToggleActivity::class.java).setAction(CommandToggleActivity.ACTION_ON)
            .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        return AssistantLauncher.startFromBackground(ctx, i) { log(it) }
    }
}

/**
 * 透明跳板：從前景啟動麥克風前台服務（快速設定磚、Agent API 都經過這裡），順便要麥克風權限。
 * 沒有任何畫面，做完立刻結束。
 */
class CommandToggleActivity : Activity() {
    /** 螢幕關著或鎖定時：先亮螢幕、蓋在鎖定畫面上，等畫面真的顯示（onResume）才啟動收音 */
    private var waitResume = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when {
            intent?.action == ACTION_OFF -> { CommandMode.stop(this); finish() }
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            needsWake(this) -> {
                // Android 14 起麥克風前台服務只能在 APP 顯示中啟動；螢幕關著時畫面不算顯示，會被系統擋下
                setShowWhenLocked(true)
                setTurnScreenOn(true)
                waitResume = true
                CommandMode.log("螢幕關著或鎖定中：先亮螢幕再開啟")
                // 診斷：畫面一直沒顯示（被系統擋下）時留紀錄，不然看起來像沒反應
                android.os.Handler(mainLooper).postDelayed({
                    if (waitResume) CommandMode.log("等了 3 秒畫面還沒顯示（系統沒讓它亮螢幕），沒有開啟")
                }, 3_000)
            }
            else -> { CommandMode.startForeground(this); finish() }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!waitResume) return
        waitResume = false
        CommandMode.log("畫面已顯示，開始收音")
        runCatching { CommandMode.startForeground(this) }
            .onFailure { CommandMode.log("鎖定中開啟失敗：${it.javaClass.simpleName}") }
        finish()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) CommandMode.startForeground(this)
        else startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    companion object {
        const val ACTION_ON = "tw.hoonsor.voicehub.command.ON"
        const val ACTION_OFF = "tw.hoonsor.voicehub.command.OFF"
        private const val REQ_MIC = 31

        fun needsWake(ctx: Context): Boolean {
            val km = ctx.getSystemService(android.app.KeyguardManager::class.java)
            val pm = ctx.getSystemService(android.os.PowerManager::class.java)
            return km.isKeyguardLocked || !pm.isInteractive
        }
    }
}

/** 快速設定磚「指令模式」：點一下開或關，磚的亮暗跟著服務狀態 */
class CommandTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = if (CommandMode.on.value) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            subtitle = if (CommandMode.on.value) "聆聽中" else "關閉"
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        if (CommandMode.on.value) {
            CommandMode.stop(this)
            onStartListening()
            return
        }
        val i = Intent(this, CommandToggleActivity::class.java).setAction(CommandToggleActivity.ACTION_ON)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(
                android.app.PendingIntent.getActivity(this, 3, i, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT),
            )
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(i)
        }
    }
}
