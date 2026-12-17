package tw.hoonsor.voicehub.agent

import org.json.JSONArray
import org.json.JSONObject

/**
 * 浮動視窗開關（overlay_list／overlay_set，2026-12-18 約定，見 docs/AGENT_PROTOCOL.md 第 3 節「浮動視窗開關」）的純邏輯：
 * 給 Hoonsor Launcher 的儀表板一鍵開關語音總控的浮動視窗並顯示目前狀態。
 * 讀系統狀態、真的開關視窗在 [BuiltinActions]；這裡只做參數判斷、組回傳，JVM 測試（OverlayTest）可直接測。
 */
object Overlays {
    /** 按鈕面板（F34） */
    const val PANEL = "panel"
    /** 指令模式（F32） */
    const val COMMAND_MODE = "command_mode"

    /** id 只能往後加（相容規則：enum 不能縮小） */
    val IDS = listOf(PANEL, COMMAND_MODE)
    val TITLES = mapOf(PANEL to "按鈕面板", COMMAND_MODE to "指令模式")

    /** 一個浮動視窗目前的狀態；ready=false 時 reason 寫還不能開的原因與要開哪個權限 */
    data class State(val id: String, val on: Boolean, val ready: Boolean, val reason: String = "") {
        val title: String get() = TITLES[id] ?: id
    }

    fun listData(states: List<State>): JSONObject = JSONObject().put(
        "overlays",
        JSONArray().apply {
            states.forEach { s ->
                put(
                    JSONObject().put("id", s.id).put("title", s.title).put("on", s.on).put("ready", s.ready)
                        .apply { if (!s.ready) put("reason", s.reason) },
                )
            }
        },
    )

    /** 「按鈕面板開著、指令模式關著」 */
    fun listSummary(states: List<State>): String =
        states.joinToString("、") { s -> s.title + if (s.on) "開著" else "關著" }

    fun list(states: List<State>): AgentResult = AgentResult.ok(listSummary(states), listData(states))

    /** overlay_set 的判斷結果 */
    sealed class Plan {
        /** 直接回這個結果（未知 id、已經是要求的狀態、還不能開） */
        data class Done(val result: AgentResult) : Plan()
        /** 要真的把 [id] 切成 [on] */
        data class Change(val id: String, val on: Boolean) : Plan()
    }

    /**
     * 依參數與目前狀態決定要做什麼。on 沒給＝切換。
     * 關閉一律可以做；開啟時 ready=false 回 PERMISSION（message 就是 reason）。
     */
    fun plan(params: JSONObject, current: (String) -> State?): Plan {
        val id = params.optString("id", "").trim()
        if (id.isEmpty()) return Plan.Done(AgentResult.fail(AgentApi.INVALID_PARAMS, "缺少參數：id"))
        val state = (if (id in IDS) current(id) else null)
            ?: return Plan.Done(AgentResult.fail(AgentApi.NOT_FOUND, "語音總控沒有叫「$id」的浮動視窗，可用的有：${IDS.joinToString("、")}"))
        val target = when {
            !params.has("on") || params.isNull("on") -> !state.on
            params.opt("on") is Boolean -> params.getBoolean("on")
            else -> return Plan.Done(AgentResult.fail(AgentApi.INVALID_PARAMS, "on 要是 true 或 false"))
        }
        if (target == state.on) return Plan.Done(unchanged(state))
        if (target && !state.ready) return Plan.Done(AgentResult.fail(AgentApi.PERMISSION_DENIED, state.reason.ifBlank { "${state.title}還不能開" }))
        return Plan.Change(id, target)
    }

    /** 已經是要求的狀態：直接成功，沒有東西要復原（undo 為 null） */
    fun unchanged(state: State): AgentResult =
        AgentResult.ok("${state.title}本來就${if (state.on) "開著" else "關著"}", JSONObject().put("id", state.id).put("on", state.on))

    /**
     * 切換完成。[actual] 是執行後讀到的真實狀態；[requested] 是要求的狀態（指令模式要等服務起來，可能還沒跟上，
     * 這時 data.pending=true）。undo 一律是「切回要求的相反」。
     */
    fun changed(id: String, requested: Boolean, actual: Boolean): AgentResult {
        val title = TITLES[id] ?: id
        val pending = actual != requested
        val summary = when {
            !pending -> "已${if (actual) "開啟" else "關閉"}$title"
            requested -> "已要求開啟$title，還在啟動中"
            else -> "已要求關閉$title，還在關閉中"
        }
        return AgentResult.ok(
            summary,
            JSONObject().put("id", id).put("on", actual).apply { if (pending) put("pending", true) },
            JSONObject().put("action", "overlay_set").put("params", JSONObject().put("id", id).put("on", !requested)),
        )
    }
}
