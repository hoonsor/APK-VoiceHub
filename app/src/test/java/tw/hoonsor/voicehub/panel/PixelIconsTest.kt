package tw.hoonsor.voicehub.panel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PixelIconsTest {
    private val required = listOf(
        "ball", "flashlight", "play", "pause", "play_pause", "next", "prev", "stop", "vol_up", "vol_down",
        "mute", "mic", "star", "heart", "home", "gear", "bolt", "sun", "moon", "bell", "lock", "camera",
        "music", "wifi", "bluetooth", "phone", "message", "map",
    )

    @Test fun everyIconIs16x16() {
        for ((name, _) in PixelIcons.all) {
            val g = PixelIcons.grid(name)
            assertNotNull("缺少圖示 $name", g)
            assertEquals("$name 行數", 16, g!!.size)
            g.forEachIndexed { i, row -> assertEquals("$name 第 $i 行長度：「$row」", 16, row.length) }
        }
    }

    @Test fun charsAreInPalette() {
        for ((name, _) in PixelIcons.all) {
            PixelIcons.grid(name)!!.forEachIndexed { i, row ->
                row.forEach { ch ->
                    assertTrue("$name 第 $i 行有未知字元 '$ch'", ch == PixelIcons.TRANSPARENT || PixelIcons.palette.containsKey(ch))
                }
            }
        }
    }

    @Test fun iconsAreNotEmpty() {
        for ((name, _) in PixelIcons.all) {
            val opaque = PixelIcons.grid(name)!!.sumOf { r -> r.count { it != PixelIcons.TRANSPARENT } }
            assertTrue("$name 幾乎是空的", opaque >= 20)
        }
    }

    @Test fun namesUniqueAndComplete() {
        val names = PixelIcons.all.map { it.first }
        assertEquals("名稱重複", names.size, names.toSet().size)
        assertTrue("至少 28 個", names.size >= 28)
        required.forEach { assertTrue("缺少 $it", it in names) }
        PixelIcons.all.forEach { assertTrue("${it.first} 沒有中文標題", it.second.isNotBlank()) }
    }

    @Test fun unknownNameIsNull() {
        assertNull(PixelIcons.grid("no_such_icon"))
        assertNull(PixelIcons.pixels("no_such_icon"))
    }

    @Test fun prevMirrorsNext() {
        val next = PixelIcons.grid("next")!!
        val prev = PixelIcons.grid("prev")!!
        next.indices.forEach { assertEquals(next[it].reversed(), prev[it]) }
    }

    @Test fun pixelsAndTint() {
        val px = PixelIcons.pixels("ball")!!
        assertEquals(256, px.size)
        assertEquals(0, px[0]) // 左上角透明
        val tinted = PixelIcons.pixels("ball", 0xFF4D8FF0.toInt())!!
        assertEquals(0, tinted[0]) // 上色不影響透明
        // 上色後外框比白色部分暗（保留明暗差）
        val outline = tinted[5] // 第 0 行第 5 格是 K
        val white = tinted[10 * 16 + 5] // 第 10 行是白色
        assertTrue((outline and 0xFF) < (white and 0xFF))
        assertEquals(0xFF, (white ushr 24) and 0xFF)
    }
}
