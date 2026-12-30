package tw.hoonsor.voicehub

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import tw.hoonsor.voicehub.agent.Orchestrator
import tw.hoonsor.voicehub.agent.ToolRegistry
import tw.hoonsor.voicehub.data.Settings
import tw.hoonsor.voicehub.dispatch.DispatchService
import tw.hoonsor.voicehub.share.ReferenceOutbox
import tw.hoonsor.voicehub.ui.MainActivity
import tw.hoonsor.voicehub.voice.Speaker

/** 全 APP 共用的單例 */
object Graph {
    lateinit var app: Context
        private set
    lateinit var settings: Settings
        private set
    lateinit var registry: ToolRegistry
        private set
    lateinit var orchestrator: Orchestrator
        private set
    lateinit var dispatch: DispatchService
        private set
    lateinit var references: ReferenceOutbox
        private set
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var speakerInstance: Speaker? = null
    val speaker: Speaker
        get() = speakerInstance ?: Speaker(app).also { speakerInstance = it }

    fun init(context: Context) {
        app = context.applicationContext
        settings = Settings(app)
        dispatch = DispatchService(app) { settings.dispatchBaseUrl }
        references = ReferenceOutbox(app, { settings.workshopBaseUrl }, { settings.inboxBaseUrl }, { settings.bridgeBaseUrl })
        registry = ToolRegistry(app)
        orchestrator = Orchestrator(app, settings, registry)
    }
}

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // APP 內 Log（設定 › 問題排查紀錄 可匯出給 AI 排查）；最先初始化，後面出錯才記得到
        tw.hoonsor.log.HLog.init(this, if (packageName.endsWith(".lab")) "VoiceHub-LAB" else "VoiceHub")
        tw.hoonsor.backup.AutoBackup.logger = tw.hoonsor.backup.AutoBackup.Logger { msg -> tw.hoonsor.log.HLog.i("Backup", msg) }
        Graph.init(this)
        // 每次 APP 啟動都重排一次每日行程提醒（ColorOS 可能清掉排程）
        runCatching { tw.hoonsor.voicehub.calendar.DailyBrief.sync(this) }
        // 今天的播報時間過了卻沒唸（APP 被強制關閉，鬧鐘跟著被清掉）：發通知讓人補唸
        runCatching { tw.hoonsor.voicehub.calendar.DailyBrief.checkMissed(this) }
        // 每日自動備份（開著才排，已排好不重排）
        runCatching { tw.hoonsor.backup.AutoBackup.ensureScheduled(this) }
        // 工坊有東西在做而排程被清掉時補排（做好才會通知）
        runCatching { tw.hoonsor.voicehub.widget.StudioWidgets.resume(this) }
        // 英文 APP 名稱依發音比對：中文轉拼音用系統內建的 ICU。
        // 建立轉換器要解析大量規則（模擬器上 8 秒以上），放在主執行緒會讓啟動卡住甚至 ANR，所以延後建立並在背景先暖機
        val translit = lazy { android.icu.text.Transliterator.getInstance("Han-Latin; Latin-ASCII") }
        tw.hoonsor.voicehub.agent.Phonetic.romanize = { s -> runCatching { translit.value.transliterate(s) }.getOrDefault(s) }
        Thread({ runCatching { translit.value } }, "icu-warmup").apply { priority = Thread.MIN_PRIORITY }.start()
        // 長按桌面圖示的「設定」捷徑（不用靜態 shortcuts.xml，因為 LAB 版套件名不同）
        runCatching {
            getSystemService(ShortcutManager::class.java).dynamicShortcuts = listOf(
                ShortcutInfo.Builder(this, "settings")
                    .setShortLabel("設定")
                    .setLongLabel("設定與健康檢查")
                    .setIcon(Icon.createWithResource(this, R.drawable.ic_tile))
                    .setIntent(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_VIEW))
                    .build(),
            )
        }
    }
}
