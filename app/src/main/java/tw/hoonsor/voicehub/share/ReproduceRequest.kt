package tw.hoonsor.voicehub.share

/**
 * 分享 › 做出一樣的成品（重現）：把網址組成利姆路派工收件匣的學習單 text（純邏輯，有 JVM 測試）。
 * 規格（唯一依據）：D:\01-Project\40-利姆路\raphael-dispatch\docs\reproduce-api.md
 *
 * ```
 * 【重現】https://www.youtube.com/watch?v=XXXX
 * 訂閱頻道：是
 * 補充：只學角色動作
 * 來源：手機分享
 * ```
 * 送出走 DispatchService.submit（POST /api/voice，source_app＝voice-control），連不上就跟語音派工一樣先暫存、之後補送。
 */
object ReproduceRequest {
    const val PREFIX = "【重現】"
    const val SOURCE = "手機分享"
    private val spaces = Regex("\\s+")

    /** 只有 YouTube 網址（youtube.com、youtu.be、m.youtube.com 等）才能順便訂閱頻道 */
    fun canSubscribe(url: String): Boolean = ShareText.isYouTube(url)

    /** 訂閱旗標：勾選而且是 YouTube 才算「是」；其他網址一律「否」 */
    fun subscribeFlag(url: String, checked: Boolean): Boolean = checked && canSubscribe(url)

    /** 補充只能一行：換行與連續空白都收成一個空白 */
    fun oneLine(note: String): String = note.replace(spaces, " ").trim()

    /** 組出要送的 text；網址後面不接其他字，補充沒內容就不加那一行 */
    fun text(url: String, subscribe: Boolean, note: String): String {
        val n = oneLine(note)
        return buildString {
            append(PREFIX).append(url.trim()).append('\n')
            append("訂閱頻道：").append(if (subscribeFlag(url, subscribe)) "是" else "否").append('\n')
            if (n.isNotEmpty()) append("補充：").append(n).append('\n')
            append("來源：").append(SOURCE)
        }
    }

    /** 成功的 Toast；單號拿不到（舊版伺服器）就用伺服器的 message */
    fun sentToast(ticketId: Int, serverMessage: String): String =
        if (ticketId > 0) "已送出 #$ticketId，電腦 A 約 15 分鐘內開始做" else serverMessage

    const val OFFLINE_TOAST = "連不上派工收件匣，先存著，之後自動補送（請開 Tailscale）"
}
