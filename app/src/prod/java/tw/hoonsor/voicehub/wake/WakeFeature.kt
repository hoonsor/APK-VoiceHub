package tw.hoonsor.voicehub.wake

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** 正式版沒有喚醒詞（還在 LAB 版試用）：全部不做事，設定頁也不顯示 */
object WakeFeature {
    const val available = false
    val log: StateFlow<List<String>> = MutableStateFlow(emptyList())
    val status: StateFlow<String> = MutableStateFlow("")
    val diag: StateFlow<String> = MutableStateFlow("")
    var diagnose = false
    fun sync(ctx: Context) {}
    fun assistantOpened() {}
    fun refresh() {}
    fun assistantClosed(ctx: Context) {}
}
