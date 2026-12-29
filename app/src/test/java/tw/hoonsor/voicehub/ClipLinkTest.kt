package tw.hoonsor.voicehub

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.share.ClipLink

class ClipLinkTest {
    @Test fun picksFirstUrlOnly() {
        assertEquals(ClipLink.Found("https://www.threads.net/@a/post/x"), ClipLink.pick(false, listOf("https://www.threads.net/@a/post/x")))
        // 前後的文字不帶走，只留網址
        assertEquals(ClipLink.Found("https://youtu.be/abc"), ClipLink.pick(false, listOf("好看的影片 https://youtu.be/abc 還有 https://example.com/2")))
        // 有些 APP 把網址放在第二項或 uri 欄位
        assertEquals(ClipLink.Found("https://example.com/p"), ClipLink.pick(false, listOf("標題", null, "https://example.com/p")))
    }

    @Test fun emptyOrNoUrl() {
        assertEquals(ClipLink.None.EMPTY, ClipLink.pick(false, emptyList()))
        assertEquals(ClipLink.None.EMPTY, ClipLink.pick(false, listOf(null, "  ")))
        assertEquals(ClipLink.None.NO_URL, ClipLink.pick(false, listOf("明天三點開會")))
        assertEquals(ClipLink.None.NO_URL, ClipLink.pick(false, listOf("content://media/external/images/1")))
    }

    @Test fun sensitiveIsNeverUsed() {
        assertEquals(ClipLink.None.SENSITIVE, ClipLink.pick(true, listOf("https://example.com/?token=1")))
        assertEquals(ClipLink.None.SENSITIVE, ClipLink.pick(true, emptyList()))
    }

    /** 會讀剪貼簿的跳板不能開放給其他 APP；磚只有系統能綁 */
    @Test fun clipboardReaderIsNotExported() {
        val xml = listOf("src/main/AndroidManifest.xml", "app/src/main/AndroidManifest.xml").map(::File).first { it.exists() }.readText()
        fun tag(kind: String, name: String) = Regex("<$kind\\b[^>]*android:name=\"${Regex.escape(name)}\"[^>]*>").find(xml)!!.value
        assertTrue(tag("activity", ".share.ClipShareActivity").contains("android:exported=\"false\""))
        assertTrue(tag("service", ".share.ClipShareTileService").contains("android.permission.BIND_QUICK_SETTINGS_TILE"))
    }
}
