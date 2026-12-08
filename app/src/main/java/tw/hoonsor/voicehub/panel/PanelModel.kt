package tw.hoonsor.voicehub.panel

import org.json.JSONArray
import org.json.JSONObject

/**
 * 按鈕面板（倬 2026-12-06）：把系統功能或各自建 APP 的動作放到浮動面板的按鈕上。
 * 設定存在 settings "panelConfig"（JSON），圖示資料也放在裡面（SVG 文字、像素化後的小 PNG），跟設定一起備份。
 * 純資料與分頁邏輯，JVM 測試見 PanelModelTest。
 */

/**
 * 按鈕圖示。
 * - kind = "builtin"：內建像素圖示，ref 是 PixelIcons 的名稱（例如 "ball"、"flashlight"）
 * - kind = "iconify"：網路搜尋到的圖示，ref 是 "前綴:名稱"（例如 "picon:pokeball"），data 是下載下來的 SVG 文字
 * - kind = "image"：從相簿選的圖片，data 是像素化後的 PNG（Base64）
 * - kind = "text"：沒有圖，ref 是要顯示的 1～2 個字
 * color：單色圖示的顏色（ARGB）；null＝圖示原本的顏色（內建圖示、彩色 SVG）
 * pixelate：true＝先縮成小圖再放大成方塊，做出像素風
 */
data class IconSpec(
    val kind: String = "builtin",
    val ref: String = "star",
    val data: String = "",
    val color: Int? = null,
    val pixelate: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject().put("kind", kind).put("ref", ref).put("data", data).put("pixelate", pixelate)
        .apply { color?.let { put("color", it) } }

    companion object {
        fun fromJson(j: JSONObject?): IconSpec = if (j == null) IconSpec() else IconSpec(
            kind = j.optString("kind", "builtin"),
            ref = j.optString("ref", "star"),
            data = j.optString("data"),
            color = if (j.has("color") && !j.isNull("color")) j.optInt("color") else null,
            pixelate = j.optBoolean("pixelate", true),
        )
    }
}

/** 一顆按鈕：綁定的動作跟自訂語音指令一樣是 Agent API 的（APP 套件名、動作、參數） */
data class PanelButton(
    val id: String,
    val label: String,
    val group: String = "",
    val tags: List<String> = emptyList(),
    val icon: IconSpec = IconSpec(),
    val target: String,
    val action: String,
    val params: JSONObject = JSONObject(),
    val appLabel: String = "",
    val actionTitle: String = "",
    val enabled: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("label", label).put("group", group).put("tags", JSONArray(tags))
        .put("icon", icon.toJson()).put("target", target).put("action", action).put("params", params)
        .put("appLabel", appLabel).put("actionTitle", actionTitle).put("enabled", enabled)

    companion object {
        fun fromJson(j: JSONObject) = PanelButton(
            id = j.optString("id").ifBlank { java.util.UUID.randomUUID().toString() },
            label = j.optString("label"),
            group = j.optString("group"),
            tags = j.optJSONArray("tags")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty().filter { it.isNotBlank() },
            icon = IconSpec.fromJson(j.optJSONObject("icon")),
            target = j.optString("target"),
            action = j.optString("action"),
            params = j.optJSONObject("params") ?: JSONObject(),
            appLabel = j.optString("appLabel"),
            actionTitle = j.optString("actionTitle"),
            enabled = j.optBoolean("enabled", true),
        )
    }
}

/**
 * 面板排版。
 * cols × rows＝一頁幾顆（3×2、2×3、1×6、6×1…）；sizeDp＝每顆按鈕的邊長；
 * group＝面板只顯示某個群組（空字串＝全部）；opacity＝面板背景不透明度 0.1～1（預設 0.7 半透明）。
 */
data class PanelLayout(
    val cols: Int = 3,
    val rows: Int = 2,
    val sizeDp: Int = 64,
    val showLabels: Boolean = true,
    val opacity: Float = DEFAULT_OPACITY,
    val group: String = "",
) {
    val perPage: Int get() = (cols.coerceIn(1, MAX) * rows.coerceIn(1, MAX))

    fun toJson(): JSONObject = JSONObject().put("cols", cols).put("rows", rows).put("sizeDp", sizeDp)
        .put("showLabels", showLabels).put("opacity", opacity.toDouble()).put("opacityV", 2).put("group", group)

    companion object {
        const val MAX = 6
        /** 背景不透明度：預設半透明（倬 2026-12-08；舊版預設 0.95 看起來是整塊黑色） */
        const val DEFAULT_OPACITY = 0.7f
        const val MIN_OPACITY = 0.1f
        private const val OLD_DEFAULT_OPACITY = 0.95
        val SIZES = listOf(48 to "小", 64 to "中", 80 to "大", 96 to "特大")

        fun fromJson(j: JSONObject?): PanelLayout = if (j == null) PanelLayout() else PanelLayout(
            cols = j.optInt("cols", 3).coerceIn(1, MAX),
            rows = j.optInt("rows", 2).coerceIn(1, MAX),
            sizeDp = j.optInt("sizeDp", 64).coerceIn(40, 128),
            showLabels = j.optBoolean("showLabels", true),
            opacity = opacityOf(j),
            group = j.optString("group"),
        )

        /** 舊版（沒有 opacityV）還停在舊預設 0.95 的，視為沒調過，換成新的半透明預設 */
        private fun opacityOf(j: JSONObject): Float {
            if (!j.has("opacity")) return DEFAULT_OPACITY
            val v = j.optDouble("opacity", DEFAULT_OPACITY.toDouble())
            if (!j.has("opacityV") && kotlin.math.abs(v - OLD_DEFAULT_OPACITY) < 0.001) return DEFAULT_OPACITY
            return (if (v.isFinite()) v.toFloat() else DEFAULT_OPACITY).coerceIn(MIN_OPACITY, 1f)
        }
    }
}

data class PanelConfig(val buttons: List<PanelButton> = emptyList(), val layout: PanelLayout = PanelLayout()) {
    fun toJson(): JSONObject = JSONObject()
        .put("version", 1)
        .put("buttons", JSONArray().apply { buttons.forEach { put(it.toJson()) } })
        .put("layout", layout.toJson())

    /** 面板上要顯示的按鈕（照設定頁的順序：同群組排在一起；停用的不顯示；有指定群組只顯示那一組） */
    fun visible(group: String = layout.group): List<PanelButton> =
        PanelPaging.normalize(buttons).filter { it.enabled && (group.isBlank() || it.group == group) }

    /** 所有群組（照第一次出現的順序，不含空白） */
    fun groups(): List<String> = buttons.map { it.group }.filter { it.isNotBlank() }.distinct()

    /** 所有標籤 */
    fun tags(): List<String> = buttons.flatMap { it.tags }.distinct()

    companion object {
        fun parse(json: String): PanelConfig = runCatching {
            val j = JSONObject(json.ifBlank { "{}" })
            PanelConfig(
                buttons = j.optJSONArray("buttons")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(PanelButton::fromJson) } }
                    .orEmpty().filter { it.target.isNotBlank() && it.action.isNotBlank() },
                layout = PanelLayout.fromJson(j.optJSONObject("layout")),
            )
        }.getOrDefault(PanelConfig())
    }
}

/** 分頁（純計算） */
object PanelPaging {
    fun pageCount(total: Int, perPage: Int): Int = if (total <= 0) 1 else (total + perPage - 1) / perPage

    /** 第 page 頁（0 起算）的按鈕；超出範圍會夾回最後一頁 */
    fun <T> page(items: List<T>, page: Int, perPage: Int): List<T> {
        val p = page.coerceIn(0, pageCount(items.size, perPage) - 1)
        return items.drop(p * perPage).take(perPage)
    }

    /** 換頁（左右箭頭）：循環 */
    fun next(page: Int, total: Int, perPage: Int, delta: Int): Int {
        val n = pageCount(total, perPage)
        return ((page + delta) % n + n) % n
    }

    /** 拖曳排序：把 from 移到 to */
    fun <T> move(list: List<T>, from: Int, to: Int): List<T> {
        if (from !in list.indices || to !in list.indices || from == to) return list
        val m = list.toMutableList()
        val x = m.removeAt(from)
        m.add(to, x)
        return m
    }

    /** 依群組整理順序：同一組的按鈕排在一起，組的順序照第一次出現；組內順序不變 */
    fun normalize(list: List<PanelButton>): List<PanelButton> {
        val order = list.map { it.group }.distinct()
        return order.flatMap { g -> list.filter { it.group == g } }
    }

    /** 整組往前（delta = -1）或往後（+1）移 */
    fun moveGroup(list: List<PanelButton>, group: String, delta: Int): List<PanelButton> {
        val order = normalize(list).map { it.group }.distinct().toMutableList()
        val i = order.indexOf(group)
        val j = i + delta
        if (i < 0 || j !in order.indices) return normalize(list)
        order.add(j, order.removeAt(i))
        return order.flatMap { g -> list.filter { it.group == g } }
    }

    /** 拖曳排序（用 id）：把 fromId 移到 toId 的位置；整理後回傳 */
    fun moveById(list: List<PanelButton>, fromId: String, toId: String): List<PanelButton> {
        val n = normalize(list)
        return normalize(move(n, n.indexOfFirst { it.id == fromId }, n.indexOfFirst { it.id == toId }))
    }

    /** 拖曳時依位移量（格數）算出目標索引，夾在 0..size-1 */
    fun dragTarget(from: Int, offsetPx: Float, rowPx: Float, size: Int): Int {
        if (rowPx <= 0f || size <= 0) return from
        val steps = kotlin.math.round(offsetPx / rowPx).toInt()
        return (from + steps).coerceIn(0, size - 1)
    }
}

/** 常用的系統功能，新增按鈕時一鍵帶入（都是語音總控內建動作） */
object PanelPresets {
    data class Preset(val label: String, val icon: String, val action: String, val params: JSONObject = JSONObject())

    val all: List<Preset> get() = listOf(
        Preset("手電筒", "flashlight", "flashlight_toggle"),
        Preset("播放/暫停", "play_pause", "media_control", JSONObject().put("command", "toggle")),
        Preset("下一首", "next", "media_control", JSONObject().put("command", "next")),
        Preset("上一首", "prev", "media_control", JSONObject().put("command", "previous")),
        Preset("靜音", "mute", "volume_set", JSONObject().put("stream", "media").put("percent", 0)),
        Preset("音量 50%", "vol_up", "volume_set", JSONObject().put("stream", "media").put("percent", 50)),
        Preset("指令模式", "mic", "command_mode_toggle"),
        Preset("開始對話", "mic", "assistant_listen"),
        Preset("電量", "bolt", "battery_status"),
        Preset("今天行程", "bell", "calendar_agenda"),
    )
}
