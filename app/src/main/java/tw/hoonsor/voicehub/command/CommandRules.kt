package tw.hoonsor.voicehub.command

import tw.hoonsor.voicehub.agent.Risk

/** 指令模式的辨識方式（設定頁可選） */
enum class CommandEngine(val label: String, val note: String) {
    ONLINE_FIRST("先線上、後離線", "用 Groq 轉文字（比較準，聽到的每一句都會送到 Groq）；連不上或超過 4 秒改用手機離線辨識"),
    OFFLINE_ONLY("只用離線", "全部在手機上辨識，不上傳、不花額度；比較不準，英文 APP 名稱認不出來，也不會問 AI"),
    ;

    companion object {
        fun of(name: String?) = entries.firstOrNull { it.name == name } ?: ONLINE_FIRST
    }
}

/**
 * 指令模式的純規則（JVM 測試見 CommandRulesTest）。
 * 指令模式一直收音，旁邊的人聊天、電視聲也會被聽到，所以每一關都寧可不做。
 */
object CommandRules {
    /** 線上轉文字超過這個時間就改用離線（倬：太慢就改離線） */
    const val ONLINE_TIMEOUT_MS = 4_000L

    /** 一句話太短（「嗯」）或太長（在聊天）都不當指令 */
    const val MIN_LEN = 2
    const val MAX_LEN = 30

    /** 指令模式不做的內建動作：叫出對話畫面由喚醒詞處理，切換模式由 [modeSwitch] 處理 */
    val NOT_IN_COMMAND_MODE = setOf("assistant_listen", "command_mode_on", "command_mode_off", "command_mode_toggle")

    /** 句首是動作詞才可能是指令（前面可以有「幫我」「請」「把」） */
    private val verb = Regex(
        "^(?:幫我|請你|請|麻煩|給我|把){0,2}(?:" +
            "打開|開啟|啟動|開|關掉|關閉|關|新增|加入|加|記下|記一下|記住|記|設定|設|調|播放|放|暫停|停止|繼續|" +
            "下一|上一|查一下|查詢|查|搜尋|找|導航|提醒|傳|翻譯|拍|截圖|點擊|點|切換|切到|靜音|倒數|計時|備份|" +
            "刪掉|刪除|取消|唸|讀|打電話|打給|撥|回覆|建立|寫|存|收藏|標記|完成|勾選|移到|叫|顯示|隱藏|鎖|" +
            "音量|手電筒|下一首|上一首)",
    )

    /** 聊天常見的句型：問別人、感嘆、轉述 */
    private val chatter = Regex("你覺得|我覺得|他說|她說|剛剛|好無聊|哈哈|是不是|對不對|為什麼|怎麼會")

    private val wake = Regex("賈維斯|嘉維斯|加維斯|家維斯|甲維斯|佳維斯")
    private val modeOff = Regex("(?:關閉|關掉|結束|離開|停止|退出)(?:指令模式|浮動指令)|(?:指令模式|浮動指令)(?:關閉|關掉|結束)")
    private val modeOn = Regex("(?:開啟|打開|進入|啟動|切到|切換到)(?:指令模式|浮動指令)|(?:指令模式|浮動指令)(?:打開|開啟)")
    /** 問句（「怎麼開啟指令模式」「指令模式要怎麼關」）不是要開關，交給 AI 回答 */
    private val askAbout = Regex("怎麼|怎樣|如何|為什麼|什麼是|是什麼|嗎|呢|可以.*嗎|能不能|會不會")

    /** 離線辨識常見的同音錯字（模擬器實測：「音量」→「應量」、「待辦」→「代辦」、「記一下」→「記以下」） */
    private val offlineFixes = listOf(
        "應量" to "音量", "代辦" to "待辦", "以下" to "一下", "手電同" to "手電筒", "點機" to "點擊", "點即" to "點擊", "指令魔式" to "指令模式", "指另模式" to "指令模式",
    )

    /** 套用 [offlineFixes]（只用在離線辨識的結果） */
    fun fixOffline(text: String): String = offlineFixes.fold(text) { t, (a, b) -> t.replace(a, b) }

    /** 去掉標點與空白（Whisper 會加句號、離線辨識不會） */
    fun normalize(s: String): String = s.replace(Regex("[\\s，。、！？!?,.；;：:「」\"'…]"), "")

    /** 會刪資料、送出去、花錢的說法：指令模式一律不做，也不必問 AI（倬 2026-12-06：「刪除今天的行程」要亮黃燈） */
    private val destructive = Regex("刪除|刪掉|清除|清空|移除|丟掉|丟到垃圾桶|寄出|寄給|送出|發送|發給|付款|付錢|轉帳|匯款|購買|下單|退訂")

    /** 聽起來會刪除、送出或花錢 → true（查詢「怎麼刪除…」這類問句不算） */
    fun isDestructive(text: String): Boolean {
        val t = normalize(text)
        return destructive.containsMatchIn(t) && !askAbout.containsMatchIn(t)
    }

    fun looksLikeCommand(text: String): Boolean {
        val t = normalize(text)
        if (t.length !in MIN_LEN..MAX_LEN) return false
        if (chatter.containsMatchIn(t)) return false
        return verb.containsMatchIn(t)
    }

    /** 指令模式下說了喚醒詞（「嘿賈維斯」）：照樣叫出對話畫面（倬 2026-12-02） */
    fun isWake(text: String): Boolean = wake.containsMatchIn(normalize(text))

    /** 「關閉指令模式」→ false、「開啟指令模式」→ true、其他 null */
    fun modeSwitch(text: String): Boolean? {
        val t = normalize(text)
        return when {
            modeOff.containsMatchIn(t) -> false
            modeOn.containsMatchIn(t) -> true
            else -> null
        }
    }

    /**
     * 對話畫面裡說「開啟／關閉指令模式」：手機上直接判斷、不問 AI（倬 2026-12-03：要快、沒網路也能開）。
     * 只收短句，問句、跟別的事連在一起的句子（「然後」「順便」）都交給 AI。
     */
    fun modeSwitchCommand(text: String): Boolean? {
        val t = normalize(text)
        if (t.length > 14 || askAbout.containsMatchIn(t) || Regex("然後|接著|順便|再來|之後").containsMatchIn(t)) return null
        return modeSwitch(t)
    }

    /** 只做唯讀與可復原的動作；查不到風險（動作不存在）一律不做 */
    fun riskAllowed(risk: Risk?): Boolean = risk == Risk.READ || risk == Risk.REVERSIBLE

    /** 麥克風要不要開：對話畫面開著（它自己要用麥克風）、通話中都讓出來 */
    fun shouldListen(enabled: Boolean, assistantOpen: Boolean, inCall: Boolean): Boolean = enabled && !assistantOpen && !inCall

    /** 給 AI 的額外說明：背景收音聽到的句子，多半不是對你說的 */
    const val AI_HINT = "【指令模式】這句話是手機在背景持續收音時聽到的，可能只是使用者在跟別人聊天、自言自語或電視的聲音。" +
        "只有在這句話明確要你做某件事（而且你確定要用哪個動作、參數都齊全）時才回 calls；" +
        "不確定、像在聊天、缺參數、要問使用者問題時，一律回 {\"say\":\"\",\"calls\":[]}。" +
        "不要回問題、不要解釋，指令模式不會唸出 say。"
}
