package tw.hoonsor.voicehub.assistant

import android.app.KeyguardManager
import android.content.Context
import tw.hoonsor.voicehub.Graph

/** 螢幕鎖定時要不要叫出對話畫面（音量鍵手勢、喚醒詞共用一個設定） */
enum class LockLaunch(val label: String, val note: String) {
    OFF("不叫出", "鎖定時按對音量鍵、說喚醒詞都不理會，只記在偵測紀錄。"),
    UNLOCK("亮螢幕、解鎖後對話", "會點亮螢幕並請你用指紋、臉部或密碼解鎖，解鎖後才開始聽。別人拿到手機也問不到你的行程。"),
    DIRECT("直接在鎖定畫面對話", "不用解鎖就能問行程、設鬧鐘、派工；要打開其他 APP 時系統仍會請你解鎖。旁人也能這樣用你的手機。"),
    ;

    companion object {
        fun of(name: String?) = entries.firstOrNull { it.name == name } ?: UNLOCK
        fun current() = of(Graph.settings.lockLaunch)
        fun locked(ctx: Context) = ctx.getSystemService(KeyguardManager::class.java).isKeyguardLocked

        /** 現在可以叫出嗎（沒鎖定一定可以） */
        fun allowed(ctx: Context) = !locked(ctx) || current() != OFF
    }
}
