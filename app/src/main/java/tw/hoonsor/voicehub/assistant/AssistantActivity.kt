package tw.hoonsor.voicehub.assistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.activity.SystemBarStyle
import tw.hoonsor.voicehub.BuildConfig
import tw.hoonsor.voicehub.ui.MainActivity
import tw.hoonsor.voicehub.ui.theme.VoiceHubTheme

/**
 * 對話畫面。從桌面圖示、長按電源鍵（數位助理）、快速設定磚進來，一打開就開始聽。
 */
class AssistantActivity : ComponentActivity() {
    private val vm: AssistantViewModel by viewModels()

    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.startListening() else vm.toggleKeyboard()
    }

    /** 這次是在螢幕鎖定時叫出、而且設定要先解鎖 */
    private var needUnlock = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyLockMode()
        VolumeGestureService.sync(this)
        // 深色介面：狀態列與導覽列圖示固定用淺色
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        setContent {
            VoiceHubTheme {
                val state by vm.state.collectAsStateWithLifecycle()
                LaunchedEffect(state.closeRequested) { if (state.closeRequested) finish() }
                AssistantScreen(
                    state = state,
                    onMic = { if (hasMic()) vm.onMic() else askMic.launch(Manifest.permission.RECORD_AUDIO) },
                    onSend = vm::submitText,
                    onToggleKeyboard = vm::toggleKeyboard,
                    onConfirm = vm::answerConfirm,
                    onSettings = {
                        startActivity(Intent(this, MainActivity::class.java))
                        finish()
                    },
                    onDismiss = { finish() },
                )
            }
        }
        if (savedInstanceState == null) startSession(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // 已開著又被叫一次（再按一次電源鍵）：開新的一輪
        vm.newSession()
        applyLockMode()
        startSession(intent)
    }

    /**
     * 鎖定時被音量鍵、喚醒詞叫出：依設定點亮螢幕並顯示在鎖定畫面上。
     * 畫面已經開著又被叫一次（onNewIntent）也要重新判斷，不然沿用上次沒鎖定時的狀態，會被擋在鎖定畫面後面。
     */
    private fun applyLockMode() {
        val show = LockLaunch.locked(this) && LockLaunch.current() != LockLaunch.OFF
        setShowWhenLocked(show)
        setTurnScreenOn(show)
        needUnlock = show && LockLaunch.current() == LockLaunch.UNLOCK
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var unlockWaiter: android.content.BroadcastReceiver? = null

    /**
     * 先請倬解鎖（指紋／臉部／密碼），解鎖成功才開始聽，不在鎖定畫面上錄音。
     * 從熄屏叫出時，系統亮屏過程會把解鎖要求自動取消，所以取消時再要一次；
     * 還是被取消就停在鎖定畫面上等「使用者已解鎖」，30 秒沒解鎖才關掉。
     */
    private fun askUnlock(intent: Intent?, retry: Boolean) {
        getSystemService(android.app.KeyguardManager::class.java).requestDismissKeyguard(
            this,
            object : android.app.KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = unlocked(intent)
                override fun onDismissCancelled() {
                    if (!LockLaunch.locked(this@AssistantActivity)) unlocked(intent)
                    else if (retry) main.postDelayed({ if (!isFinishing) askUnlock(intent, retry = false) }, 800)
                    else waitForUnlock(intent)
                }
                override fun onDismissError() = waitForUnlock(intent)
            },
        )
    }

    private fun waitForUnlock(intent: Intent?) {
        if (unlockWaiter != null) return
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: Intent) = unlocked(intent)
        }
        unlockWaiter = r
        registerReceiver(r, android.content.IntentFilter(Intent.ACTION_USER_PRESENT))
        main.postDelayed({ if (needUnlock && LockLaunch.locked(this)) finish() }, 30_000)
    }

    private fun unlocked(intent: Intent?) {
        if (!needUnlock) return
        needUnlock = false
        unlockWaiter?.let { runCatching { unregisterReceiver(it) } }
        unlockWaiter = null
        startSession(intent)
    }

    override fun onDestroy() {
        unlockWaiter?.let { runCatching { unregisterReceiver(it) } }
        unlockWaiter = null
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun startSession(intent: Intent?) {
        if (needUnlock && LockLaunch.locked(this)) {
            askUnlock(intent, retry = true)
            return
        }
        // LAB 版測試入口：adb shell am start -n <pkg>/.assistant.AssistantActivity --es text "計時五分鐘"
        val injected = if (BuildConfig.FLAVOR == "lab") intent?.getStringExtra(EXTRA_TEXT) else null
        // 從說明書點例句：只放進輸入框，由倬按送出（正式版也開放，因為不會自動執行）
        val draft = intent?.getStringExtra(EXTRA_DRAFT)?.take(500)
        when {
            !injected.isNullOrBlank() -> vm.submitText(injected)
            !draft.isNullOrBlank() -> vm.prefill(draft)
            hasMic() -> vm.startListening()
            else -> askMic.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    override fun onResume() {
        super.onResume()
        lastResumedAt = android.os.SystemClock.elapsedRealtime()
        tw.hoonsor.voicehub.wake.WakeFeature.assistantOpened()
        tw.hoonsor.voicehub.command.CommandMode.assistantOpened()
    }

    companion object {
        /** 音量鍵手勢用來判斷畫面有沒有真的跳出來 */
        @Volatile var lastResumedAt = 0L
            private set
        const val EXTRA_TEXT = "text"
        const val EXTRA_DRAFT = "draft"
    }

    private fun hasMic() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    override fun onStop() {
        super.onStop()
        // 離開畫面就停止錄音，不在背景偷聽；朗讀與執行中的動作讓它做完（開別的 APP 時也要把結果唸完）
        if (!isChangingConfigurations) {
            vm.stopMic()
            tw.hoonsor.voicehub.wake.WakeFeature.assistantClosed(this)
            tw.hoonsor.voicehub.command.CommandMode.assistantClosed()
        }
    }
}
