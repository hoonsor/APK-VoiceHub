package tw.hoonsor.voicehub.command

import android.content.Context

/** 正式版沒有離線語音辨識（模型只放 LAB 版，APK 大小與穩定性考量）：全部不做事 */
object OfflineAsr {
    val available: Boolean = false
    fun load(ctx: Context): Boolean = false
    fun recognize(pcm: ShortArray, sampleRate: Int = 16_000): String? = null
    fun release() {}
}
