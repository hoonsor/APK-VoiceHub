package tw.hoonsor.voicehub.panel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IconSearchTest {
    @Test fun searchUrlBasic() {
        assertEquals("https://api.iconify.design/search?query=ball&limit=64", IconSearch.searchUrl("ball", false))
    }

    @Test fun searchUrlPixelOnly() {
        assertEquals(
            "https://api.iconify.design/search?query=ball&limit=64&prefixes=pixelarticons,picon,pixel,streamline-pixel",
            IconSearch.searchUrl(" ball ", true),
        )
    }

    @Test fun searchUrlEncodes() {
        val u = IconSearch.searchUrl("poke ball&x=1", false)!!
        assertTrue(u, u.contains("query=poke+ball%26x%3D1&"))
        val zh = IconSearch.searchUrl("球", false)!!
        assertTrue(zh, zh.contains("query=%E7%90%83&"))
    }

    @Test fun searchUrlBlankIsNull() {
        assertNull(IconSearch.searchUrl("   ", true))
    }

    @Test fun svgUrl() {
        assertEquals("https://api.iconify.design/picon/pokeball.svg", IconSearch.svgUrl("picon:pokeball"))
        assertEquals("https://api.iconify.design/pixelarticons/heart.svg?height=24", IconSearch.svgUrl("pixelarticons:heart", 24))
        assertNull(IconSearch.svgUrl("../etc:passwd"))
    }

    @Test fun idValidation() {
        assertTrue(IconSearch.isValidId("picon:pokeball"))
        assertTrue(IconSearch.isValidId("streamline-pixel:music-note-1"))
        listOf("", "picon", "picon:", ":ball", "Picon:Ball", "a:b:c", "a/b:c", "a:b?x=1", "a :b", "a:b\n").forEach {
            assertFalse("不應通過：$it", IconSearch.isValidId(it))
        }
    }

    @Test fun parseSearch() {
        val json = """{"icons":["picon:pokeball","pixelarticons:heart","BAD:id","picon:pokeball"],"total":3}"""
        assertEquals(listOf("picon:pokeball", "pixelarticons:heart"), IconSearch.parseSearch(json))
        assertEquals(emptyList<String>(), IconSearch.parseSearch("not json"))
        assertEquals(emptyList<String>(), IconSearch.parseSearch("{}"))
    }

    @Test fun looksLikeSvg() {
        assertTrue(IconSearch.looksLikeSvg("<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>"))
        assertFalse(IconSearch.looksLikeSvg("404"))
    }
}
