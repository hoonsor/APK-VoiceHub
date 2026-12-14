package tw.hoonsor.voicehub.command

import android.content.Context

/**
 * 設定頁調整膠囊外觀時的預覽（v0.38.1）。
 * - 指令模式開著：直接調現在那顆膠囊。
 * - 沒開：另外顯示一顆只供預覽的膠囊（不收音），離開設定頁就收掉。
 * 所有方法都要在主執行緒呼叫。
 */
object CapsulePreview {
    private var own: CommandCapsule? = null

    private fun target(): CommandCapsule? = CommandService.instance?.capsule ?: own

    val showing: Boolean get() = target() != null

    fun start(ctx: Context) {
        if (CommandService.instance?.capsule != null || own != null) return
        own = CommandCapsule(ctx.applicationContext) { stop() }.also { it.show() }
    }

    fun stop() {
        own?.hide()
        own = null
    }

    /** 滑桿改了：重排 */
    fun refresh() {
        target()?.relayout()
    }

    fun idle() = target()?.demo(BubbleState.LISTENING)
    fun hearing() = target()?.demo(BubbleState.HEARING, level = 0.6f)
    fun thinking() = target()?.demo(BubbleState.THINKING)
    fun shortResult() = target()?.demo(BubbleState.SUCCESS, "打開手電筒", "手電筒已打開")
    fun longResult() = target()?.demo(
        BubbleState.SUCCESS, "隨機播放音樂",
        "開始隨機播放「111010 我的最愛歌單」，共 35 首，第一首是〈晴天〉",
    )
}
