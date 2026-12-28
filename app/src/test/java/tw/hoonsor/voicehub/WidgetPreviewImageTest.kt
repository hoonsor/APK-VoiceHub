package tw.hoonsor.voicehub

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** 每個桌面小工具都要有預覽圖：倬的桌面只讀 previewImage，沒有就只顯示 APP 圖示。 */
class WidgetPreviewImageTest {
    @Test
    fun everyWidgetHasPreviewImage() {
        val res = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }
        val providers = File(res, "xml").listFiles()!!.filter { "<appwidget-provider" in it.readText() }
        assertTrue("找不到任何小工具設定檔", providers.isNotEmpty())
        providers.forEach { f ->
            val name = Regex("""android:previewImage="@drawable/(\w+)"""").find(f.readText())?.groupValues?.get(1)
            assertTrue("${f.name} 沒有 previewImage", name != null)
            val exists = res.listFiles()!!.filter { it.name.startsWith("drawable") }.any { File(it, "$name.png").isFile }
            assertTrue("${f.name} 的預覽圖 $name.png 不存在", exists)
        }
    }
}
