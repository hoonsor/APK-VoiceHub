package tw.hoonsor.voicehub

import android.media.AudioDeviceInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.command.CommandCue
import tw.hoonsor.voicehub.command.CommandRules

class CommandCueTest {
    private val bt = listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)

    private fun speak(
        enabled: Boolean = true, outputs: List<Int> = bt, open: Boolean = false, gone: Long? = null, call: Boolean = false,
    ) = CommandCue.shouldSpeak(enabled, outputs, open, gone, call)

    @Test fun 接藍牙才唸() {
        assertTrue(speak())
        assertTrue(speak(outputs = listOf(AudioDeviceInfo.TYPE_BLE_HEADSET)))
        assertFalse(speak(outputs = listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)))
        assertFalse(speak(outputs = listOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)))
        assertFalse(speak(outputs = emptyList()))
    }

    @Test fun 關掉設定或通話中不唸() {
        assertFalse(speak(enabled = false))
        assertFalse(speak(call = true))
    }

    @Test fun 對話畫面剛唸過就不重複() {
        assertFalse(speak(open = true))
        assertFalse(speak(gone = 500))
        assertTrue(speak(gone = CommandCue.ASSISTANT_GRACE_MS))
    }

    /** 萬一提示語還是被麥克風聽到，也不能反過來把指令模式關掉 */
    @Test fun 開啟提示語不會被當成關閉() {
        assertFalse(CommandRules.modeSwitchCommand(CommandCue.TEXT_ON) == false)
    }
}
