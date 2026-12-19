package tw.hoonsor.voicehub.agent

import tw.hoonsor.voicehub.bridge.SessionBridgeAsk
import tw.hoonsor.voicehub.bridge.SessionBridgeTrigger
import tw.hoonsor.voicehub.calendar.CalendarCommand
import tw.hoonsor.voicehub.calendar.CalendarTrigger
import tw.hoonsor.voicehub.command.CommandRules
import tw.hoonsor.voicehub.dispatch.DispatchTrigger
import java.time.LocalDateTime

/**
 * 本機句型路由表（v0.45.1）：一句話在問 AI 之前，由上往下比對 [RULES]，第一條對上的規則接手。
 *
 * - 規則只做「判斷是不是這種句子」（純函式，JVM 測試直接跑）；真正執行在 Orchestrator 的處理器。
 * - 處理器可以「放手」：句子對上了但現在做不了（方格句型但手機沒有開放 grid_* 的 APP、開 APP 但找不到很像的、
 *   行事曆沒權限），就交給下一條也對上的規則，全部放手才問 AI。
 * - **改順序、加規則只改 [RULES]**，並在 IntentRouterTest 補「例句 → 規則」；會搶到別的規則時測試會紅。
 *
 * 不在這張表裡的：**待回答的追問**（接續對話等確認、語音總機問第幾個、「好了嗎」重問、行事曆等確定、
 * 動作等確定、只說「派工」後的內容）。它們看的是上一句留下的狀態，一定比句型優先，在 Orchestrator.handle 開頭處理。
 */
object IntentRouter {

    /** 比對需要的東西；全部由呼叫端先準備好，表本身不碰 Android */
    class Input(
        val utterance: String,
        val now: LocalDateTime,
        /** 設定 › 常用地點（名稱 → 地點） */
        val places: Map<String, String> = emptyMap(),
        /** 自訂語音指令完全符合（語音總機的句型遇到它要讓；排序見 [RULES]） */
        val customMatched: Boolean = false,
        /** 30 分鐘內有電腦 A 的目前對話（決定「問它〈問題〉」成不成立） */
        val hasCurrentSession: Boolean = false,
        /** 目前對話的標題與暱稱（「問一下鍵盤〈問題〉」的名稱要是其中之一） */
        val currentSessionNames: List<String> = emptyList(),
    )

    /** 規則對上後交給處理器的內容 */
    sealed interface Route {
        data class DispatchStatus(val id: Int) : Route
        data object DispatchList : Route
        data class BridgeCommand(val command: SessionBridgeTrigger.Command) : Route
        data class BridgeMessage(val message: SessionBridgeTrigger.Message) : Route
        data class BridgeQuery(val query: SessionBridgeTrigger.Query) : Route
        data class BridgeAsk(val ask: SessionBridgeAsk.Ask) : Route
        data class Dispatch(val request: DispatchTrigger.Request) : Route
        data object CalendarEdit : Route
        data class CalendarAgenda(val day: Int) : Route
        data class PlaceShortcut(val name: String) : Route
        data class PlaceGoTo(val place: String) : Route
        data class CommandMode(val on: Boolean) : Route
        data object Custom : Route
        data class Grid(val call: OfflineParser.Call) : Route
        data class Fast(val call: OfflineParser.Call) : Route
    }

    /** [id] 給測試與 Log 用；[note] 寫為什麼排在這裡 */
    class Rule(val id: String, val title: String, val note: String, val match: (Input) -> Route?)

    data class Hit(val rule: Rule, val route: Route)

    val RULES: List<Rule> = listOf(
        Rule("dispatch_status", "查派工單", "「第 3 號派工單進度」：要比派工觸發詞早，不然會被當成新的派工") {
            DispatchTrigger.statusQuery(it.utterance)?.let(Route::DispatchStatus)
        },
        Rule("dispatch_list", "列出派工單", "「我的派工單有哪些」") {
            if (DispatchTrigger.listQuery(it.utterance)) Route.DispatchList else null
        },
        Rule("bridge_command", "語音總機：切換／打開視窗／暱稱", "「切換至鍵盤視窗，告訴我目前狀況」；語音總機四條都要比派工觸發詞早（「利姆路專案做到哪」開頭是觸發詞「利姆路」），自訂語音指令完全符合時讓給它") {
            if (it.customMatched) null else SessionBridgeTrigger.command(it.utterance)?.let(Route::BridgeCommand)
        },
        Rule("bridge_message", "語音總機：接續對話", "「跟語音總控說：把測試跑一遍」") {
            if (it.customMatched) null else SessionBridgeTrigger.message(it.utterance)?.let(Route::BridgeMessage)
        },
        Rule("bridge_query", "語音總機：查狀況", "「利姆路專案做到哪」「最常用的對話最新回應」") {
            if (it.customMatched) null else SessionBridgeTrigger.parse(it.utterance)?.let(Route::BridgeQuery)
        },
        Rule("bridge_ask", "語音總機：問電腦", "「問它〈問題〉」：只在 30 分鐘內有目前對話時成立") {
            if (it.customMatched) null
            else SessionBridgeAsk.parse(it.utterance, it.hasCurrentSession, it.currentSessionNames)?.let(Route::BridgeAsk)
        },
        Rule("dispatch", "派工／專案規劃", "觸發詞本機判斷、原話直送，不經 AI（派工規格）") {
            DispatchTrigger.parse(it.utterance)?.let(Route::Dispatch)
        },
        Rule("calendar_edit", "行事曆新增／改時間／刪除", "手機上解析、先唸確認；沒權限且沒講「行事曆」時處理器會放手") {
            if (CalendarCommand.parse(it.utterance, it.now) != null) Route.CalendarEdit else null
        },
        Rule("calendar_agenda", "查行程", "「明天有什麼行程」：內容只在手機上整理，不經 AI") {
            CalendarTrigger.parse(it.utterance, it.now.toLocalDate())?.let(Route::CalendarAgenda)
        },
        Rule("place_shortcut", "常用地點導航", "「回家」「導航去公司」：只講常用地點") {
            Places.shortcut(it.utterance, it.places)?.let(Route::PlaceShortcut)
        },
        Rule("place_goto", "去＋地點", "「去涮金鍋」：不讓 AI 誤判成待辦事項") {
            Places.goTo(it.utterance)?.let(Route::PlaceGoTo)
        },
        Rule("command_mode", "開關指令模式", "要快、沒網路也能開") {
            CommandRules.modeSwitchCommand(it.utterance)?.let(Route::CommandMode)
        },
        Rule("custom", "自訂語音指令", "設定 › 自訂語音指令，說法完全符合") {
            if (it.customMatched) Route.Custom else null
        },
        Rule("grid", "手勢精靈方格", "「點擊 5 之 9」；手機沒有開放 grid_* 的 APP 時處理器放手") {
            GridPhrase.match(it.utterance)?.let(Route::Grid)
        },
        Rule("fast", "常用簡單指令", "開 APP、音量、手電筒、計時、電量…；開 APP 找不到很像的 APP 時處理器放手") {
            FastPath.match(it.utterance)?.let(Route::Fast)
        },
    )

    /** 依表的順序列出所有對上的規則（懶惰求值：處理器接手後，後面的規則不會再比對） */
    fun matches(input: Input): Sequence<Hit> =
        RULES.asSequence().mapNotNull { r -> r.match(input)?.let { Hit(r, it) } }

    /** 第一條對上的規則 id；全部沒對上（交給 AI）回 null。測試用 */
    fun firstRule(input: Input): String? = matches(input).firstOrNull()?.rule?.id
}
