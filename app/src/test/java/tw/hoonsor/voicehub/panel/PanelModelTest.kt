package tw.hoonsor.voicehub.panel

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelModelTest {
    private fun b(id: String, group: String = "", tags: List<String> = emptyList(), enabled: Boolean = true) =
        PanelButton(id = id, label = "按鈕$id", group = group, tags = tags, target = "tw.x", action = "a_$id", enabled = enabled)

    @Test fun roundTrip() {
        val c = PanelConfig(
            listOf(
                b("1", "遊戲", listOf("常用")).copy(icon = IconSpec("iconify", "picon:pokeball", "<svg/>", 0xFFFF0000.toInt(), true), params = JSONObject().put("name", "抓寶")),
                b("2").copy(icon = IconSpec("text", "電")),
            ),
            PanelLayout(cols = 1, rows = 6, sizeDp = 80, showLabels = false, opacity = 0.5f, group = "遊戲"),
        )
        val back = PanelConfig.parse(c.toJson().toString())
        assertEquals(2, back.buttons.size)
        assertEquals(c.layout, back.layout)
        val one = back.buttons[0]
        assertEquals("picon:pokeball", one.icon.ref)
        assertEquals("<svg/>", one.icon.data)
        assertEquals(0xFFFF0000.toInt(), one.icon.color)
        assertEquals("抓寶", one.params.getString("name"))
        assertEquals(listOf("常用"), one.tags)
        assertNull(back.buttons[1].icon.color)
    }

    @Test fun parseBadInputGivesDefaults() {
        assertEquals(PanelConfig(), PanelConfig.parse("不是 JSON"))
        assertEquals(PanelConfig(), PanelConfig.parse(""))
        // 沒有動作的按鈕丟掉；超出範圍的排版夾回去
        val c = PanelConfig.parse("""{"buttons":[{"id":"x","label":"空"}],"layout":{"cols":99,"rows":0,"sizeDp":5,"opacity":3}}""")
        assertTrue(c.buttons.isEmpty())
        assertEquals(PanelLayout.MAX, c.layout.cols)
        assertEquals(1, c.layout.rows)
        assertEquals(40, c.layout.sizeDp)
        assertEquals(1f, c.layout.opacity)
    }

    @Test fun visibleGroupsTags() {
        val c = PanelConfig(listOf(b("1", "音樂", listOf("常用")), b("2", "遊戲"), b("3", "音樂", listOf("常用", "車上")), b("4", "遊戲", enabled = false), b("5")))
        assertEquals(listOf("1", "3", "2", "5"), c.visible("").map { it.id }) // 同群組排在一起
        assertEquals(listOf("1", "3"), c.visible("音樂").map { it.id })
        assertEquals(listOf("2"), c.visible("遊戲").map { it.id })
        assertEquals(listOf("音樂", "遊戲"), c.groups())
        assertEquals(listOf("常用", "車上"), c.tags())
    }

    @Test fun paging() {
        val items = (1..12).toList()
        assertEquals(2, PanelPaging.pageCount(12, 6))
        assertEquals(3, PanelPaging.pageCount(13, 6))
        assertEquals(1, PanelPaging.pageCount(0, 6))
        assertEquals(listOf(7, 8, 9, 10, 11, 12), PanelPaging.page(items, 1, 6))
        assertEquals(listOf(7, 8, 9, 10, 11, 12), PanelPaging.page(items, 9, 6)) // 超出夾回最後一頁
        assertEquals(1, PanelPaging.next(0, 12, 6, 1))
        assertEquals(0, PanelPaging.next(1, 12, 6, 1)) // 循環
        assertEquals(1, PanelPaging.next(0, 12, 6, -1))
        assertEquals(6, PanelLayout(cols = 1, rows = 6).perPage)
        assertEquals(6, PanelLayout(cols = 6, rows = 1).perPage)
    }

    @Test fun moveAndNormalize() {
        assertEquals(listOf(2, 3, 1), PanelPaging.move(listOf(1, 2, 3), 0, 2))
        assertEquals(listOf(3, 1, 2), PanelPaging.move(listOf(1, 2, 3), 2, 0))
        assertEquals(listOf(1, 2, 3), PanelPaging.move(listOf(1, 2, 3), 5, 0))

        val list = listOf(b("1", "A"), b("2", "B"), b("3", "A"), b("4", ""), b("5", "B"))
        assertEquals(listOf("1", "3", "2", "5", "4"), PanelPaging.normalize(list).map { it.id })
        assertEquals(listOf("2", "5", "1", "3", "4"), PanelPaging.moveGroup(list, "B", -1).map { it.id })
        assertEquals(listOf("1", "3", "4", "2", "5"), PanelPaging.moveGroup(list, "B", 1).map { it.id })
        assertEquals(listOf("1", "3", "2", "5", "4"), PanelPaging.moveGroup(list, "A", -1).map { it.id }) // 已在最前面
        assertEquals(listOf("3", "1", "2", "5", "4"), PanelPaging.moveById(list, "3", "1").map { it.id })
    }

    @Test fun dragTarget() {
        assertEquals(2, PanelPaging.dragTarget(0, 130f, 60f, 5))
        assertEquals(0, PanelPaging.dragTarget(3, -500f, 60f, 5))
        assertEquals(4, PanelPaging.dragTarget(3, 500f, 60f, 5))
        assertEquals(3, PanelPaging.dragTarget(3, 20f, 60f, 5)) // 不到半格不動
        assertEquals(1, PanelPaging.dragTarget(1, 100f, 0f, 5))
    }

    @Test fun presetsUseBuiltinActions() {
        val names = tw.hoonsor.voicehub.agent.BuiltinCatalog.actions.map { it.name }.toSet()
        PanelPresets.all.forEach { p ->
            assertTrue("${p.action} 不是內建動作", p.action in names)
            val spec = tw.hoonsor.voicehub.agent.BuiltinCatalog.actions.first { it.name == p.action }
            val req = spec.params.optJSONArray("required")
            if (req != null) for (i in 0 until req.length()) assertTrue("${p.label} 少了 ${req.getString(i)}", p.params.has(req.getString(i)))
        }
    }

    @Test fun opacityDefaultIsTranslucentAndOldDefaultMigrates() {
        assertEquals(PanelLayout.DEFAULT_OPACITY, PanelLayout().opacity)
        // 舊版存的 0.95（沒有 opacityV）＝沒調過 → 換成新預設
        assertEquals(PanelLayout.DEFAULT_OPACITY, PanelLayout.fromJson(org.json.JSONObject("""{"opacity":0.95}""")).opacity)
        // 舊版使用者自己調過的值保留
        assertEquals(0.5f, PanelLayout.fromJson(org.json.JSONObject("""{"opacity":0.5}""")).opacity)
        // 新版存的 0.95 是使用者自己選的，保留
        val saved = PanelLayout(opacity = 0.95f).toJson()
        assertEquals(0.95f, PanelLayout.fromJson(saved).opacity, 0.0001f)
        // 下限 0.1
        assertEquals(PanelLayout.MIN_OPACITY, PanelLayout.fromJson(org.json.JSONObject("""{"opacity":0.01,"opacityV":2}""")).opacity)
        assertEquals(PanelLayout.DEFAULT_OPACITY, PanelLayout.fromJson(org.json.JSONObject("{}")).opacity)
    }
}
