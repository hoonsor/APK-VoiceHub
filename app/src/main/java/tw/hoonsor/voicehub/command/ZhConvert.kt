package tw.hoonsor.voicehub.command

import android.content.Context
import android.util.Log

/**
 * 簡體轉繁體（台灣字形），給離線語音辨識用：模型輸出是簡體字。
 *
 * 只做逐字查表（字表在 assets/s2t.txt，來源 OpenCC，見檔頭），不處理詞彙層級的一對多
 * （例如「头发」會變「頭發」）；指令常見字已在字表最後手動覆寫成台灣用法。
 * 查不到的字（英數、標點、本來就是繁體）原樣保留。
 */
object ZhConvert {
    private const val TAG = "ZhConvert"
    private const val ASSET = "s2t.txt"

    /** 簡體字碼位 → 繁體字串；null 表示還沒載入 */
    @Volatile private var table: Map<Int, String>? = null

    /** 從 assets/s2t.txt 載入（只載一次，執行緒安全）；讀檔失敗就維持原樣輸出 */
    fun init(ctx: Context) {
        if (table != null) return
        synchronized(this) {
            if (table != null) return
            runCatching {
                ctx.assets.open(ASSET).bufferedReader(Charsets.UTF_8).useLines { load(it) }
            }.onFailure { Log.w(TAG, "簡轉繁字表載入失敗，辨識結果維持簡體", it) }
        }
    }

    /** 逐字查表；查不到原樣；init 前呼叫就原樣回傳 */
    fun toTraditional(s: String): String {
        val t = table ?: return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val mapped = t[cp]
            if (mapped != null) sb.append(mapped) else sb.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    /** 測試用：從字表內容載入。格式「簡<TAB>繁」，略過 # 開頭與空行；後面的行覆蓋前面的 */
    internal fun load(lines: Sequence<String>) {
        val m = HashMap<Int, String>(4096)
        for (raw in lines) {
            val line = raw.trimEnd('\r', '\n')
            if (line.isEmpty() || line.startsWith("#")) continue
            val tab = line.indexOf('\t')
            if (tab <= 0) continue
            val key = line.substring(0, tab)
            // 鍵必須剛好一個字（可能是擴充區的代理對）
            if (key.codePointCount(0, key.length) != 1) continue
            val value = line.substring(tab + 1).trim().split(' ').first()
            if (value.isNotEmpty()) m[key.codePointAt(0)] = value
        }
        table = m
    }
}
