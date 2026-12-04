package tw.hoonsor.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.Date

/** android-logkit 純邏輯測試（hoonsor-kit 模組，跟著模組一起複製） */
class HLogTest {
    @Test fun maskTaiwanIdAndPhones() {
        assertEquals("身分證 A********* 結束", HLog.mask("身分證 A123456789 結束"))
        assertEquals("小寫 F*********", HLog.mask("小寫 f223456789"))
        assertEquals("手機 09**-***-*** 與 09**-***-***", HLog.mask("手機 0912-345-678 與 +886 912 345 678"))
        assertEquals("緊貼中文09**-***-***號", HLog.mask("緊貼中文0912345678號"))
        assertEquals("市話 (0*)****-****", HLog.mask("市話 02-2345-6789"))
        assertEquals("市話 (0*)****-****", HLog.mask("市話 (02)2345-6789"))
    }

    @Test fun maskEmailAndKeys() {
        assertEquals("寄給 <email>", HLog.mask("寄給 someone.x@gmail.com"))
        assertEquals("Authorization: Bearer <已遮罩>", HLog.mask("Authorization: Bearer abcdefghijklmnop"))
        assertEquals("key <金鑰已遮罩> ok", HLog.mask("key sk-abcdefghijklmnopqrstuvwxyz ok"))
        assertEquals("url?api_key=<已遮罩>&x=1", HLog.mask("url?api_key=abcdef123456&x=1"))
    }

    @Test fun maskLeavesOrdinaryLogAlone() {
        val s = "2026-12-05 07:00:01.234 I [main] Alarm: 排程 07:00，id 1263206401，音量 5 → 6，hotkey: abcdefgh"
        assertEquals(s, HLog.mask(s))
        assertEquals("版本 v0.21.1（2101）", HLog.mask("版本 v0.21.1（2101）"))
    }

    @Test fun formatLineHasTimeLevelThreadTagAndMasks() {
        val cal = Calendar.getInstance().apply { set(2026, 11, 5, 7, 0, 1); set(Calendar.MILLISECOND, 234) }
        val line = HLog.formatLine(cal.timeInMillis, 'W', "main", "Brief", "打給 0912345678")
        assertEquals("2026-12-05 07:00:01.234 W [main] Brief: 打給 09**-***-***", line)
    }

    @Test fun formatLineTruncatesHugeMessages() {
        val line = HLog.formatLine(0, 'I', "t", "x", "字".repeat(HLog.MAX_MESSAGE + 10))
        assertTrue(line.contains("截斷，原長 ${HLog.MAX_MESSAGE + 10} 字"))
    }

    @Test fun fileAndExportNames() {
        assertEquals("app.log", HLog.fileName(0))
        assertEquals("app.3.log", HLog.fileName(3))
        val d = Calendar.getInstance().apply { set(2026, 11, 5, 7, 12) }.time
        assertEquals("VoiceHub-log-20261205-0712.txt", HLog.exportName("VoiceHub", d))
        assertTrue(HLog.isExportName("VoiceHub-LAB-log-20261205-0712.txt"))
        assertFalse(HLog.isExportName("../app.log"))
        assertFalse(HLog.isExportName("app.log"))
        assertFalse(HLog.isExportName("x-log-20261205-0712.txt/../../a"))
        assertFalse(HLog.isExportName(null))
    }

    @Test fun sizeAndReasonTexts() {
        assertEquals("512 B", HLog.sizeText(512))
        assertEquals("2 KB", HLog.sizeText(2048))
        assertEquals("1.5 MB", HLog.sizeText(1572864))
        assertTrue(HLog.reasonText(13).contains("OTHER"))
        assertTrue(HLog.bucketText(45).contains("RESTRICTED"))
        assertTrue(HLog.reasonText(99).contains("99"))
    }

    @Test fun stackTextIsCapped() {
        fun deep(n: Int): Nothing = if (n == 0) throw IllegalStateException("boom") else deep(n - 1)
        val t = runCatching { deep(100) }.exceptionOrNull()!!
        val s = HLog.stackText(t)
        assertTrue(s.startsWith("java.lang.IllegalStateException: boom"))
        assertTrue(s.contains("…（共"))
        assertTrue(s.lines().size <= 61)
        Date() // 保持 import
    }
}
