package tw.hoonsor.voicehub

import org.junit.Assert.assertEquals
import org.junit.BeforeClass
import org.junit.Test
import tw.hoonsor.voicehub.command.ZhConvert
import java.io.File

/** 用真正打包進 APK 的字表（app/src/main/assets/s2t.txt）測簡轉繁 */
class ZhConvertTest {
    companion object {
        @BeforeClass @JvmStatic fun loadTable() {
            ZhConvert.load(File("src/main/assets/s2t.txt").readLines(Charsets.UTF_8).asSequence())
        }
    }

    @Test fun commandPhrases() {
        assertEquals("開啟點擊功能", ZhConvert.toTraditional("开启点击功能"))
        assertEquals("音量調到五", ZhConvert.toTraditional("音量调到五"))
        assertEquals("打開手電筒", ZhConvert.toTraditional("打开手电筒"))
        assertEquals("明天後天", ZhConvert.toTraditional("明天后天"))
        assertEquals("關閉指令模式", ZhConvert.toTraditional("关闭指令模式"))
    }

    @Test fun taiwanOverrides() {
        assertEquals("這裡", ZhConvert.toTraditional("这里"))
        assertEquals("台灣", ZhConvert.toTraditional("台湾"))
        assertEquals("幾點鐘", ZhConvert.toTraditional("几点钟"))
        assertEquals("什麼", ZhConvert.toTraditional("什么"))
        assertEquals("為什麼", ZhConvert.toTraditional("为什么"))
        assertEquals("只要", ZhConvert.toTraditional("只要"))
        assertEquals("關燈", ZhConvert.toTraditional("关灯"))
    }

    @Test fun asciiAndTraditionalUnchanged() {
        assertEquals("YouTube 123 abc!", ZhConvert.toTraditional("YouTube 123 abc!"))
        assertEquals("開啟藍牙", ZhConvert.toTraditional("開啟藍牙"))
        assertEquals("", ZhConvert.toTraditional(""))
    }

    @Test fun laterLinesOverrideAndCommentsSkipped() {
        try {
            ZhConvert.load(sequenceOf("# 註解\t不算", "后\t后", "后\t後 后", "", "abc\t壞"))
            assertEquals("後", ZhConvert.toTraditional("后"))
            assertEquals("#abc", ZhConvert.toTraditional("#abc"))
        } finally {
            loadTable()
        }
    }
}
