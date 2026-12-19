package tw.hoonsor.voicehub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.agent.IntentRouter
import java.time.LocalDateTime

/**
 * 路由表的「例句 → 規則」對照（v0.45.1）。
 * 改 IntentRouter.RULES 的順序或某條規則的句型時，這裡會告訴你哪些句子換了去處。
 * null＝沒有本機規則對上，交給 AI。
 * 歷史上搶錯過的句子都放進來（版本號寫在旁邊），避免同樣的錯再犯。
 */
class IntentRouterTest {
    private val now = LocalDateTime.of(2026, 12, 19, 10, 0)
    private val places = mapOf("家" to "台北車站", "公司" to "市政府")

    private fun rule(
        s: String,
        custom: Boolean = false,
        current: Boolean = false,
        names: List<String> = emptyList(),
    ) = IntentRouter.firstRule(IntentRouter.Input(s, now, places, custom, current, names))

    private fun check(expected: String?, vararg sentences: String, custom: Boolean = false, current: Boolean = false) {
        for (s in sentences) assertEquals("「$s」", expected, rule(s, custom = custom, current = current))
    }

    @Test fun dispatchQueriesBeforeNewDispatch() {
        check("dispatch_status", "12號單做好了沒", "十五號單的狀態")
        check("dispatch_list", "我的派工單有哪些", "還有哪些派工單沒做完", "列出派工單")
    }

    @Test fun dispatchAndProjectPlanning() {
        check("dispatch", "幫我派工，記帳", "派工，記帳", "請派工，加一個功能", "專案規劃。")
        // v0.44.1、v0.44.2：開專案的一般講法
        check("dispatch", "開一個新專案，記帳", "新專案，記帳", "建立一個專案，記帳", "規劃新專案，記帳")
    }

    @Test fun notDispatch() {
        // v0.10.1：沒說「派工」不可以派工
        check(null, "新增專案筆記")
        // 「開專案會議」會先被「開 APP」對上；找不到很像的 APP 時處理器放手，交給 AI
        assertEquals("fast", rule("開專案會議"))
        assertTrue(rule("待辦事項新增APP自動備份") != "dispatch")
    }

    @Test fun bridgeBeforeDispatchTrigger() {
        // 「利姆路專案做到哪」開頭是派工觸發詞「利姆路」，要先被語音總機接走
        check("bridge_query", "利姆路專案做到哪", "語音總控現在做到哪", "語音總控最新回應")
        check("bridge_message", "跟這個對話說先別部署", "告訴這個對話先別部署")
        check("bridge_command", "切換至鍵盤視窗，告訴我目前狀況", "打開鍵盤視窗")
    }

    @Test fun bridgeAskNeedsCurrentSession() {
        assertEquals("bridge_ask", rule("問它第五十項是什麼", current = true))
        assertTrue(rule("問它第五十項是什麼", current = false) != "bridge_ask")
    }

    @Test fun customCommandWinsOverBridgeOnly() {
        // 自訂指令完全符合時，語音總機的四條規則讓給它
        assertEquals("custom", rule("語音總控最新回應", custom = true))
        // 但派工、行事曆、地點、指令模式排在自訂指令前面（目前的順序）
        assertEquals("dispatch", rule("派工，記帳", custom = true))
        assertEquals("command_mode", rule("開啟指令模式", custom = true))
        // 沒有別的規則對上時，自訂指令接手
        assertEquals("custom", rule("抓寶可夢", custom = true))
    }

    @Test fun calendar() {
        check("calendar_edit", "行事曆新增明天下午三點到五點研習", "幫我新增行程明天早上八點到九點朝會", "把後天下午三點家長會加到行事曆")
        check("calendar_agenda", "明天有什麼行程", "下週三有什麼活動")
    }

    @Test fun placesBeforeAi() {
        check("place_shortcut", "回家", "導航去公司")
        // v0.5.1：「去涮金鍋」被 AI 當成待辦
        check("place_goto", "去涮金鍋", "導航到台北車站", "帶我去最近的全聯")
    }

    @Test fun commandModeSwitch() {
        check("command_mode", "開啟指令模式", "關閉指令模式")
    }

    @Test fun gridThenFast() {
        check("grid", "點擊 5 之 9", "連點三下 5 之 9", "點 5 之 9 連點 3 下")
        check(null, "點擊 5 之 10", "連點 50 下 5")    // 小格只有 1～9、連點次數有上限
        check("fast", "打開手電筒", "計時五分鐘", "媒體音量調到三十", "還剩多少電", "五點叫我")
    }

    @Test fun gridAndFastBothMatchKeepsOrder() {
        // 方格與常用指令都對上時，方格排前面；方格處理器放手（沒有手勢精靈）才換常用指令
        val hits = IntentRouter.matches(IntentRouter.Input("開啟點擊功能", now)).map { it.rule.id }.toList()
        assertEquals("grid", hits.firstOrNull())
    }

    @Test fun goesToAi() {
        check(null, "今天天氣如何", "幫我想一個生日祝福", "提醒我明天交報告")
    }

    @Test fun ruleIdsAreUnique() {
        val ids = IntentRouter.RULES.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
    }
}
