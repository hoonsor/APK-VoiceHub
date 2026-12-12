package tw.hoonsor.voicehub.command

/**
 * 指令模式在畫面上的狀態顯示：舊的浮動小圓點 [CommandBubble]，或上方包住鏡頭孔的膠囊 [CommandCapsule]（v0.34.0）。
 * 所有方法都必須在主執行緒呼叫。
 *
 * 狀態分兩種：持續狀態（LISTENING、HEARING、THINKING、PAUSED）跟一次性結果（SUCCESS、NOT_COMMAND、FAILED、BLOCKED）。
 * 結果會顯示一陣子再回到持續狀態；CommandService 先呼叫 [setLast] 再呼叫 [setState] 結果，所以顯示結果時 [setLast] 的文字已經是這一句。
 */
interface CommandIndicator {
    fun show()
    fun hide()
    fun setState(state: BubbleState)
    /** 0～1 的收音音量 */
    fun setLevel(level: Float)
    /** 最後一句：heard＝聽到的中文，result＝結果說明（例如「打開手電筒」「失敗：…」「不是指令，沒有動作」） */
    fun setLast(heard: String, result: String)
    /** 暫停原因（「對話中，暫停」「通話中，暫停」），null＝沒暫停 */
    fun setPausedReason(reason: String?)
}
