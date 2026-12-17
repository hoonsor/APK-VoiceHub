package tw.hoonsor.voicehub

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.agent.ActionSpec
import tw.hoonsor.voicehub.agent.AgentApi
import tw.hoonsor.voicehub.agent.AgentCatalog
import tw.hoonsor.voicehub.agent.BuiltinCatalog
import tw.hoonsor.voicehub.agent.Overlays
import tw.hoonsor.voicehub.agent.Risk
import tw.hoonsor.voicehub.agent.Schema
import tw.hoonsor.voicehub.ai.Planner
import tw.hoonsor.voicehub.manual.Manual
import java.io.File
import java.time.LocalDateTime

/** 浮動視窗開關（overlay_list／overlay_set）與 external 欄位（2026-12-18 約定） */
class OverlayTest {
    private val panelOff = Overlays.State(Overlays.PANEL, on = false, ready = true)
    private val panelOn = Overlays.State(Overlays.PANEL, on = true, ready = true)
    private val cmdNotReady = Overlays.State(Overlays.COMMAND_MODE, on = false, ready = false, reason = "要先允許語音總控使用麥克風")

    private fun states(vararg s: Overlays.State): (String) -> Overlays.State? = { id -> s.firstOrNull { it.id == id } }

    // ---------- external 欄位 ----------

    @Test fun externalRoundTripsAndIsOmittedWhenFalse() {
        val ext = ActionSpec("x_set", "x", "", Risk.REVERSIBLE, Schema.obj(), listOf("a", "b"), external = true)
        assertTrue(ext.toJson().getBoolean("external"))
        assertTrue(ActionSpec.fromJson(ext.toJson()).external)
        val plain = ActionSpec("y_list", "y", "", Risk.READ, Schema.obj(), listOf("a"))
        assertFalse("沒有 external 時不輸出欄位（舊 manifest 不變）", plain.toJson().has("external"))
        assertFalse(ActionSpec.fromJson(plain.toJson()).external)
        assertFalse(ext.listed)
        assertTrue(plain.listed)
    }

    @Test fun overlayActionsAreExternalInBuiltinCatalog() {
        listOf("overlay_list", "overlay_set").forEach { n ->
            val a = BuiltinCatalog.actions.first { it.name == n }
            assertTrue("$n 要標 external", a.external)
            assertTrue("$n 照協定至少 2 句例句", a.examples.size >= 2)
        }
        assertEquals(Risk.READ, BuiltinCatalog.actions.first { it.name == "overlay_list" }.risk)
        assertEquals(Risk.REVERSIBLE, BuiltinCatalog.actions.first { it.name == "overlay_set" }.risk)
    }

    @Test fun externalActionsAreNotGivenToAi() {
        val remote = AgentCatalog(
            "桌面", "tw.hoonsor.launcher", "1", "",
            listOf(
                ActionSpec("page_go", "跳頁", "", Risk.REVERSIBLE, Schema.obj(), listOf("a", "b")),
                ActionSpec("overlay_list", "浮動視窗狀態", "", Risk.READ, Schema.obj(), listOf("a", "b"), external = true),
            ),
        )
        val prompt = Planner.systemPrompt(listOf(remote, BuiltinCatalog.catalog("tw.hoonsor.voicehub", "0")), LocalDateTime.of(2026, 12, 18, 9, 0))
        assertFalse("external 動作不給 AI", prompt.contains("- overlay_list"))
        assertFalse("external 動作不給 AI", prompt.contains("- overlay_set"))
        assertTrue("一般動作照給", prompt.contains("- page_go"))
        // 原本的 EXTERNAL_ONLY 行為不變
        assertFalse(prompt.contains("- assistant_listen"))
        assertFalse(prompt.contains("- command_mode_toggle"))
        assertTrue(prompt.contains("- command_mode_on"))
    }

    @Test fun manualUncoveredSkipsExternal() {
        val file = listOf(File("../docs/manual/MANUAL.md"), File("docs/manual/MANUAL.md")).first { it.exists() }
        val doc = Manual.parse(file.readText(Charsets.UTF_8))
        val r = Manual.Resolver(listOf(BuiltinCatalog.catalog("tw.hoonsor.voicehub", "0"))) { false }
        val un = r.uncovered(doc).flatMap { it.second }
        assertFalse("external 動作不該列為說明書尚未收錄：$un", un.any { it.startsWith("overlay_") })
    }

    // ---------- overlay_set 判斷 ----------

    @Test fun unknownIdIsNotFound() {
        val p = Overlays.plan(JSONObject().put("id", "weather_bubble"), states(panelOff))
        val r = (p as Overlays.Plan.Done).result
        assertFalse(r.ok)
        assertEquals(AgentApi.NOT_FOUND, r.errorCode)
    }

    @Test fun missingOnToggles() {
        assertEquals(Overlays.Plan.Change(Overlays.PANEL, true), Overlays.plan(JSONObject().put("id", "panel"), states(panelOff)))
        assertEquals(Overlays.Plan.Change(Overlays.PANEL, false), Overlays.plan(JSONObject().put("id", "panel"), states(panelOn)))
    }

    @Test fun alreadyInStateSucceedsWithoutUndo() {
        val r = (Overlays.plan(JSONObject().put("id", "panel").put("on", true), states(panelOn)) as Overlays.Plan.Done).result
        assertTrue(r.ok)
        assertTrue(r.data!!.getBoolean("on"))
        assertNull(r.undo)
    }

    @Test fun notReadyCannotOpenButCanClose() {
        val r = (Overlays.plan(JSONObject().put("id", "command_mode").put("on", true), states(cmdNotReady)) as Overlays.Plan.Done).result
        assertEquals(AgentApi.PERMISSION_DENIED, r.errorCode)
        assertTrue(r.errorMessage!!.contains("麥克風"))
        val onButNotReady = cmdNotReady.copy(on = true)
        assertEquals(Overlays.Plan.Change(Overlays.COMMAND_MODE, false), Overlays.plan(JSONObject().put("id", "command_mode").put("on", false), states(onButNotReady)))
    }

    @Test fun badOnTypeIsInvalid() {
        val r = (Overlays.plan(JSONObject().put("id", "panel").put("on", "yes"), states(panelOff)) as Overlays.Plan.Done).result
        assertEquals(AgentApi.INVALID_PARAMS, r.errorCode)
    }

    @Test fun changedHasRealStateAndUndo() {
        val r = Overlays.changed(Overlays.PANEL, requested = true, actual = true)
        assertEquals("已開啟按鈕面板", r.summary)
        assertEquals("panel", r.data!!.getString("id"))
        assertTrue(r.data!!.getBoolean("on"))
        assertFalse(r.data!!.has("pending"))
        assertEquals("overlay_set", r.undo!!.getString("action"))
        assertFalse(r.undo!!.getJSONObject("params").getBoolean("on"))
        // 指令模式服務還沒起來：回真實狀態＋pending
        val p = Overlays.changed(Overlays.COMMAND_MODE, requested = true, actual = false)
        assertFalse(p.data!!.getBoolean("on"))
        assertTrue(p.data!!.getBoolean("pending"))
    }

    @Test fun listShape() {
        val r = Overlays.list(listOf(panelOn, cmdNotReady))
        assertEquals("按鈕面板開著、指令模式關著", r.summary)
        val arr = r.data!!.getJSONArray("overlays")
        assertEquals(2, arr.length())
        val p = arr.getJSONObject(0)
        assertEquals("按鈕面板", p.getString("title"))
        assertFalse("ready 時不帶 reason", p.has("reason"))
        val c = arr.getJSONObject(1)
        assertFalse(c.getBoolean("ready"))
        assertTrue(c.getString("reason").isNotBlank())
        Overlays.IDS.forEach { assertTrue("id 只用 a-z0-9_", it.matches(Regex("[a-z0-9_]+"))) }
        Overlays.TITLES.values.forEach { assertTrue("title 4–8 字：$it", it.length in 4..8) }
    }
}
