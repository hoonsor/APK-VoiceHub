package tw.hoonsor.voicehub.agent

import org.json.JSONObject

/**
 * 手勢精靈「方格點擊」的固定句型：直接轉成 grid_* 動作，不問 AI（AI 連不上時也能用，也比較快）。
 * 只認整句完全符合的說法；找不到開放 grid_* 動作的 APP 時，Orchestrator 會改交給 AI。
 * 純邏輯，有 JVM 測試（GridPhraseTest）。動作規格見手勢精靈的 docs/agent-manifest.json。
 */
object GridPhrase {
    const val SHOW = "grid_show"
    const val HIDE = "grid_hide"
    const val TAP = "grid_tap"
    const val SWIPE = "grid_swipe"
    const val REPEAT = "grid_repeat"
    val ACTIONS = setOf(SHOW, HIDE, TAP, SWIPE, REPEAT)

    private const val N = "[0-9零〇一二兩三四五六七八九十百]+"
    /** 「5 之 9」的「之」，語音辨識常寫成同音字 */
    private const val OF = "(?:之|支|隻|知|只|的第|的|-|－)"
    private const val NOUN = "(?:點擊功能|點擊方格|點擊模式|方格點擊|方格|格子)"

    private val show = Regex("^(?:幫我|請)?(?:打開|開啟|啟動|開|叫出|顯示|叫出來)$NOUN$|^(?:把)?$NOUN(?:叫出來|打開|開起來|拿出來)$")
    private val hide = Regex("^(?:幫我|請)?(?:關閉|關掉|關|收起|收起來|隱藏|取消)$NOUN$|^(?:把)?$NOUN(?:關掉|關閉|收起來|收起|不用了|拿掉)$")
    private val repeat = Regex("^(?:再點一次|再按一次|再點一遍|再按一遍|重複點擊|重複上一次點擊|再點|再按)$")

    /** 點擊 5 之 9／點 12／長按 3 之 5／連點 5 之 9 三下／點 5 之 9 連點 3 下 */
    private val tap = Regex("^(?:幫我)?(點擊|點選|點|按|長按|連點)($N)(?:$OF($N))?(?:格|小格)?(?:(長按)|(?:連點|點|按)($N)(?:下|次))?(?:下|次)?$")
    /** 連點三下 5 之 9 */
    private val tapCountFirst = Regex("^(?:幫我)?連點($N)(?:下|次)($N)(?:$OF($N))?(?:格|小格)?$")
    /** 從 5 之 9 滑到 13 之 2／5 滑到 13 */
    private val swipe = Regex("^(?:幫我)?(?:從)?($N)(?:$OF($N))?(?:滑到|滑去|滑向|拖到|拉到)($N)(?:$OF($N))?$")

    /**
     * 做完要接著聽下一句、不收起對話視窗的動作：叫出方格（之後一定接著說要點哪一格）；
     * 或 APP 在結果 data 放 expectsAnswer=true。失敗時照原本的規則（失敗本來就會再聽）。
     */
    fun waitsNext(action: String, ok: Boolean, data: JSONObject?): Boolean =
        ok && (action == SHOW || data?.optBoolean("expectsAnswer") == true)

    /**
     * APP 會在 delayMs 後點畫面（grid_tap／grid_swipe／grid_repeat 的結果都帶 delayMs）：
     * 對話視窗要馬上收起、不等唸完回覆，也不管「自動收起」設定，否則點到的是對話視窗本身。
     */
    fun closesNow(ok: Boolean, data: JSONObject?): Boolean = ok && data?.has("delayMs") == true

    fun match(raw: String): OfflineParser.Call? {
        val t = OfflineParser.normalize(raw)
        if (t.isEmpty() || t.length > 24) return null
        if (show.matches(t)) return OfflineParser.Call(SHOW, JSONObject())
        if (hide.matches(t)) return OfflineParser.Call(HIDE, JSONObject())
        if (repeat.matches(t)) return OfflineParser.Call(REPEAT, JSONObject())

        tap.matchEntire(t)?.let { m ->
            val (verb, b, c, longTail, countTail) = m.destructured
            val p = cell(b, c) ?: return null
            if (verb == "長按" || longTail.isNotEmpty()) p.put("longPress", true)
            val count = if (countTail.isNotEmpty()) ChineseNumber.parse(countTail) else null
            if (count != null) {
                if (count !in 1..20) return null
                if (count > 1) p.put("count", count)
            }
            return OfflineParser.Call(TAP, p)
        }
        tapCountFirst.matchEntire(t)?.let { m ->
            val (countText, b, c) = m.destructured
            val count = ChineseNumber.parse(countText)?.takeIf { it in 1..20 } ?: return null
            val p = cell(b, c) ?: return null
            if (count > 1) p.put("count", count)
            return OfflineParser.Call(TAP, p)
        }
        swipe.matchEntire(t)?.let { m ->
            val (fb, fc, tb, tc) = m.destructured
            val from = cell(fb, fc) ?: return null
            val to = cell(tb, tc) ?: return null
            val p = JSONObject().put("fromBlock", from.getInt("block")).put("toBlock", to.getInt("block"))
            if (from.has("cell")) p.put("fromCell", from.getInt("cell"))
            if (to.has("cell")) p.put("toCell", to.getInt("cell"))
            return OfflineParser.Call(SWIPE, p)
        }
        return null
    }

    /** 區塊 1～99、小格 1～9；超出就當成不是方格句型 */
    private fun cell(blockText: String, cellText: String): JSONObject? {
        val block = ChineseNumber.parse(blockText)?.takeIf { it in 1..99 } ?: return null
        val p = JSONObject().put("block", block)
        if (cellText.isNotEmpty()) {
            val c = ChineseNumber.parse(cellText)?.takeIf { it in 1..9 } ?: return null
            p.put("cell", c)
        }
        return p
    }
}
