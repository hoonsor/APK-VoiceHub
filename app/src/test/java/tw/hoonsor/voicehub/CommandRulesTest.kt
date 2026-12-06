package tw.hoonsor.voicehub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.agent.Risk
import tw.hoonsor.voicehub.command.CommandEngine
import tw.hoonsor.voicehub.command.CommandRules

class CommandRulesTest {
    @Test fun commandsPassGate() {
        listOf(
            "新增待辦明天買牛奶", "記一下明天要交報告", "查一下明天天氣", "打開LINE", "幫我把音量調到五",
            "點擊二十三之一", "倒數計時三分鐘", "播放音樂。", "提醒我五點開會", "導航到學校",
        ).forEach { assertTrue(it, CommandRules.looksLikeCommand(it)) }
    }

    @Test fun chatterIgnored() {
        listOf(
            "今天中午要吃什麼", "剛剛那個會議好無聊", "嗯", "你覺得打開窗戶好不好",
            "他說明天要開會", "好", "哈哈哈", "我覺得新增那個功能不錯",
            "打開" + "很長很長".repeat(10),
        ).forEach { assertFalse(it, CommandRules.looksLikeCommand(it)) }
    }

    @Test fun wakeAndModeSwitch() {
        assertTrue(CommandRules.isWake("嘿，賈維斯"))
        assertTrue(CommandRules.isWake("嘿嘉維斯"))
        assertFalse(CommandRules.isWake("打開手電筒"))
        assertEquals(false, CommandRules.modeSwitch("關閉指令模式"))
        assertEquals(false, CommandRules.modeSwitch("結束指令模式。"))
        assertEquals(false, CommandRules.modeSwitch("指令模式關掉"))
        assertEquals(true, CommandRules.modeSwitch("開啟指令模式"))
        assertNull(CommandRules.modeSwitch("打開手電筒"))
    }

    @Test fun offlineHomophones() {
        assertEquals("音量調到五", CommandRules.fixOffline("應量調到五"))
        assertEquals("新增待辦明天買牛奶", CommandRules.fixOffline("新增代辦明天買牛奶"))
        assertEquals("記一下明天要交報告", CommandRules.fixOffline("記以下明天要交報告"))
        assertEquals("打開手電筒", CommandRules.fixOffline("打開手電筒"))
    }

    @Test fun localModeSwitchInConversation() {
        assertEquals(true, CommandRules.modeSwitchCommand("開啟指令模式"))
        assertEquals(true, CommandRules.modeSwitchCommand("幫我打開指令模式。"))
        assertEquals(true, CommandRules.modeSwitchCommand("進入指令模式"))
        assertEquals(true, CommandRules.modeSwitchCommand("打開浮動指令"))
        assertEquals(true, CommandRules.modeSwitchCommand("切換到指令模式"))
        assertEquals(false, CommandRules.modeSwitchCommand("關閉指令模式"))
        assertEquals(false, CommandRules.modeSwitchCommand("把指令模式關掉"))
        // 問句、複合句、無關的句子交給 AI
        assertNull(CommandRules.modeSwitchCommand("怎麼開啟指令模式"))
        assertNull(CommandRules.modeSwitchCommand("指令模式可以開嗎"))
        assertNull(CommandRules.modeSwitchCommand("開啟指令模式然後打開手電筒"))
        assertNull(CommandRules.modeSwitchCommand("打開手電筒"))
        assertNull(CommandRules.modeSwitchCommand("開啟點擊功能"))
    }

    @Test fun onlySafeRisks() {
        assertTrue(CommandRules.riskAllowed(Risk.READ))
        assertTrue(CommandRules.riskAllowed(Risk.REVERSIBLE))
        assertFalse(CommandRules.riskAllowed(Risk.DESTRUCTIVE))
        assertFalse(CommandRules.riskAllowed(null)) // 找不到動作：不做
    }

    @Test fun listenOnlyWhenFree() {
        assertTrue(CommandRules.shouldListen(enabled = true, assistantOpen = false, inCall = false))
        assertFalse(CommandRules.shouldListen(enabled = true, assistantOpen = true, inCall = false))
        assertFalse(CommandRules.shouldListen(enabled = true, assistantOpen = false, inCall = true))
        assertFalse(CommandRules.shouldListen(enabled = false, assistantOpen = false, inCall = false))
    }

    @Test fun engineDefault() {
        assertEquals(CommandEngine.ONLINE_FIRST, CommandEngine.of(null))
        assertEquals(CommandEngine.OFFLINE_ONLY, CommandEngine.of("OFFLINE_ONLY"))
    }

    /** 倬 2026-12-06 實機：「刪除今天的行程」被送去問 AI、亮紅燈；要直接亮黃燈不做 */
    @Test fun destructiveBlockedLocally() {
        listOf("刪除今天的行程。", "把這封信寄給老闆", "清空待辦", "幫我轉帳五百元", "送出表單").forEach {
            assertTrue(it, CommandRules.isDestructive(it))
        }
        listOf("打開手電筒", "音量調到30", "下一首", "怎麼刪除行程", "新增待辦明天買牛奶").forEach {
            assertFalse(it, CommandRules.isDestructive(it))
        }
    }
}
