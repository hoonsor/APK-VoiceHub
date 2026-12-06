package tw.hoonsor.voicehub.panel

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 網路搜尋圖示：Iconify 公開 API（api.iconify.design，免金鑰）。
 * 只送搜尋關鍵字與圖示 id，不送任何個人資料。
 * URL 組字串、id 驗證、回應解析都是純函式，JVM 測試見 IconSearchTest。
 */
object IconSearch {
    private const val TAG = "IconSearch"
    const val BASE = "https://api.iconify.design"

    /** 像素風圖示集（「只找像素風」開關打開時限定這幾套） */
    val PIXEL_PREFIXES = listOf("pixelarticons", "picon", "pixel", "streamline-pixel")

    private const val TIMEOUT_MS = 10_000
    private const val MAX_SVG_BYTES = 256 * 1024
    private val ID_RE = Regex("^[a-z0-9-]+:[a-z0-9-]+$")

    /** 圖示 id 是否合法（"前綴:名稱"，只允許小寫英數與連字號） */
    fun isValidId(id: String): Boolean = ID_RE.matches(id)

    /** 搜尋網址；關鍵字空白回傳 null */
    fun searchUrl(query: String, pixelOnly: Boolean): String? {
        val q = query.trim()
        if (q.isEmpty()) return null
        val enc = URLEncoder.encode(q, "UTF-8")
        val sb = StringBuilder("$BASE/search?query=$enc&limit=64")
        if (pixelOnly) sb.append("&prefixes=").append(PIXEL_PREFIXES.joinToString(","))
        return sb.toString()
    }

    /** SVG 網址；id 不合法回傳 null。height 非 null 時加 ?height= */
    fun svgUrl(id: String, height: Int? = null): String? {
        if (!isValidId(id)) return null
        val (prefix, name) = id.split(':', limit = 2)
        return "$BASE/$prefix/$name.svg" + (height?.let { "?height=$it" } ?: "")
    }

    /** 解析搜尋回應的 icons 陣列，只留合法 id */
    fun parseSearch(json: String): List<String> = runCatching {
        val arr = JSONObject(json).optJSONArray("icons") ?: return emptyList()
        (0 until arr.length()).map { arr.optString(it) }.filter { isValidId(it) }.distinct()
    }.getOrDefault(emptyList())

    /** 看起來是不是 SVG（避免把錯誤頁當圖示存起來） */
    fun looksLikeSvg(text: String): Boolean = text.contains("<svg", ignoreCase = true) && text.contains("</svg>", ignoreCase = true)

    /** 搜尋；失敗回傳空清單 */
    suspend fun search(query: String, pixelOnly: Boolean): List<String> {
        val url = searchUrl(query, pixelOnly) ?: return emptyList()
        return withContext(Dispatchers.IO) {
            runCatching { parseSearch(get(url)) }
                .onFailure { Log.w(TAG, "搜尋失敗：${it.message}") }
                .getOrDefault(emptyList())
        }
    }

    /** 下載 SVG 文字；id 不合法或失敗回傳 null */
    suspend fun svg(id: String, height: Int? = null): String? {
        val url = svgUrl(id, height) ?: run { Log.w(TAG, "圖示 id 格式不符，不發請求：$id"); return null }
        return withContext(Dispatchers.IO) {
            runCatching { get(url).takeIf { looksLikeSvg(it) } }
                .onFailure { Log.w(TAG, "下載 SVG 失敗 $id：${it.message}") }
                .getOrNull()
        }
    }

    private fun get(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "GET"
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.setRequestProperty("Accept", "application/json, image/svg+xml")
            val code = conn.responseCode
            if (code != 200) error("HTTP $code")
            val bytes = conn.inputStream.use { input ->
                val buf = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    buf.write(chunk, 0, n)
                    if (buf.size() > MAX_SVG_BYTES) error("回應太大")
                }
                buf.toByteArray()
            }
            return String(bytes, Charsets.UTF_8)
        } finally {
            conn.disconnect()
        }
    }
}
