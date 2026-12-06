package tw.hoonsor.voicehub

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tw.hoonsor.voicehub.agent.ActionSpec
import tw.hoonsor.voicehub.agent.AgentCatalog
import tw.hoonsor.voicehub.agent.ParamOptions
import tw.hoonsor.voicehub.agent.Risk

class ParamOptionsTest {
    private fun act(name: String, risk: Risk, props: JSONObject = JSONObject(), required: List<String> = emptyList()) =
        ActionSpec(name, name, "", risk, JSONObject().put("type", "object").put("properties", props).put("required", JSONArray(required)), emptyList())

    private val str = JSONObject().put("type", "string")
    private val gesture = AgentCatalog(
        "手勢精靈", "com.gesturebox.auto", "1.21.0", "",
        listOf(
            act("script_list", Risk.READ),
            act("script_run", Risk.REVERSIBLE, JSONObject().put("name", str).put("loops", JSONObject().put("type", "integer")), listOf("name")),
            act("workflow_list", Risk.READ),
            act("workflow_run", Risk.REVERSIBLE, JSONObject().put("name", str)),
        ),
    )
    private val todo = AgentCatalog(
        "待辦", "tw.hoonsor.todo", "0.3.0", "",
        listOf(
            act("list_list", Risk.READ),
            act("todo_list", Risk.READ, JSONObject().put("list", str)),
            act("todo_add", Risk.REVERSIBLE, JSONObject().put("title", str).put("list", str), listOf("title")),
            act("todo_complete", Risk.REVERSIBLE, JSONObject().put("id", JSONObject().put("type", "integer"))),
        ),
    )

    /** 倬的例子：「抓寶可夢」綁手勢精靈的某個腳本 → 腳本名稱從 script_list 讀 */
    @Test fun conventionFindsListAction() {
        val run = gesture.action("script_run")!!
        assertEquals("script_list", ParamOptions.sourceFor(gesture, run, "name", str)?.action)
        assertNull(ParamOptions.sourceFor(gesture, run, "loops", JSONObject().put("type", "integer")))
        assertEquals("workflow_list", ParamOptions.sourceFor(gesture, gesture.action("workflow_run")!!, "name", str)?.action)
        assertEquals("list_list", ParamOptions.sourceFor(todo, todo.action("todo_add")!!, "list", str)?.action)
        assertEquals("todo_list", ParamOptions.sourceFor(todo, todo.action("todo_complete")!!, "id", JSONObject().put("type", "integer"))?.action)
        assertNull("待辦的 title 是新內容，不該從清單選", ParamOptions.sourceFor(todo, todo.action("todo_add")!!, "title", str))
        assertEquals("list_list", ParamOptions.sourceFor(todo, todo.action("todo_list")!!, "list", str)?.action)
        val photo = AgentCatalog("照片", "tw.hoonsor.photo", "1", "", listOf(
            act("album_list", Risk.READ),
            act("album_rename", Risk.REVERSIBLE, JSONObject().put("album", str).put("name", str)),
            act("album_delete", Risk.DESTRUCTIVE, JSONObject().put("album", str)),
        ))
        assertEquals("album_list", ParamOptions.sourceFor(photo, photo.action("album_rename")!!, "album", str)?.action)
        assertNull("改名的 name 是新名字", ParamOptions.sourceFor(photo, photo.action("album_rename")!!, "name", str))
        assertEquals("album_list", ParamOptions.sourceFor(photo, photo.action("album_delete")!!, "album", str)?.action)
    }

    @Test fun explicitDeclarationWins() {
        val prop = JSONObject().put("type", "string").put("x-options", JSONObject().put("action", "workflow_list").put("items", "flows").put("value", "key"))
        val src = ParamOptions.sourceFor(gesture, gesture.action("script_run")!!, "name", prop)!!
        assertEquals("workflow_list", src.action)
        val data = JSONObject().put("flows", JSONArray().put(JSONObject().put("key", "k1").put("name", "早上例行")))
        assertEquals(listOf("k1" to "早上例行"), ParamOptions.parse(data, "name", src).map { it.value to it.label })
    }

    @Test fun parseListResults() {
        val scripts = JSONObject().put("scripts", JSONArray().put(JSONObject().put("name", "寶可夢自動抓寶").put("steps", 5)).put(JSONObject().put("name", "每日簽到")))
            .put("current", "每日簽到")
        assertEquals(listOf("寶可夢自動抓寶", "每日簽到"), ParamOptions.parse(scripts, "name", ParamOptions.Source("script_list")).map { it.value })
        val lists = JSONObject().put("lists", JSONArray().put(JSONObject().put("id", 3).put("name", "工作")))
        val o = ParamOptions.parse(lists, "id", ParamOptions.Source("list_list")).single()
        assertEquals(3, o.value)
        assertEquals("工作（3）", o.label)
        assertEquals(listOf("A", "B"), ParamOptions.parse(JSONObject().put("names", JSONArray(listOf("A", "B", "A"))), "name", ParamOptions.Source("x_list")).map { it.value })
        assertEquals(0, ParamOptions.parse(JSONObject().put("count", 0), "name", ParamOptions.Source("x_list")).size)
    }
}
