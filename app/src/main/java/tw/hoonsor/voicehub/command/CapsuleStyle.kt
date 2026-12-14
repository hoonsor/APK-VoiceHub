package tw.hoonsor.voicehub.command

import android.content.SharedPreferences

/**
 * 指令膠囊的外觀設定（v0.38.1）：設定頁用滑桿調，改了馬上重排。
 * 倬 2026-12-14：之前幾版自動算的大小都不對，改成讓倬自己調、看結果。
 *
 * 單位都是 dp（字級是 sp）；0 或 -1 代表「自動」：
 * - [heightDp] 0＝依鏡頭孔大小自動
 * - [minWidthDp] 0＝貼合內容
 * - [maxWidthDp] 0＝螢幕寬扣掉兩側邊距
 * - [gapDp] -1＝鏡頭孔寬＋兩側各 4dp
 */
data class CapsuleStyle(
    val heightDp: Int = DEF_HEIGHT,
    val minWidthDp: Int = DEF_MIN_WIDTH,
    val maxWidthDp: Int = DEF_MAX_WIDTH,
    val textSp: Float = DEF_TEXT_SP,
    val gapDp: Int = DEF_GAP,
    val dx: Int = DEF_DX,
    val dy: Int = DEF_DY,
    val drag: Boolean = false,
) {
    fun save(p: SharedPreferences) {
        p.edit()
            .putInt(K_HEIGHT, heightDp).putInt(K_MIN_W, minWidthDp).putInt(K_MAX_W, maxWidthDp)
            .putFloat(K_TEXT, textSp).putInt(K_GAP, gapDp)
            .putInt(K_DX, dx).putInt(K_DY, dy).putBoolean(K_DRAG, drag)
            .apply()
    }

    companion object {
        const val PREFS = "command_capsule"
        const val K_HEIGHT = "heightDp"
        const val K_MIN_W = "minWidthDp"
        const val K_MAX_W = "maxWidthDp"
        const val K_TEXT = "textSp"
        const val K_GAP = "gapDp"
        const val K_DX = "dx"
        const val K_DY = "dy"
        const val K_DRAG = "drag"

        /** 預設值＝倬 2026-12-14 在 OPPO Reno 14F 上用滑桿調好的數字（v0.39.1） */
        const val DEF_HEIGHT = 28
        const val DEF_MIN_WIDTH = 93
        const val DEF_MAX_WIDTH = 202
        const val DEF_TEXT_SP = 11f
        const val DEF_GAP = -1
        const val DEF_DX = -2
        const val DEF_DY = 4

        val HEIGHT_RANGE = 16..60
        val MIN_WIDTH_RANGE = 0..240
        val MAX_WIDTH_RANGE = 0..400
        val TEXT_RANGE = 8f..16f
        val GAP_RANGE = -1..100
        val DX_RANGE = -200..200
        val DY_RANGE = -60..80

        /** 舊版 dx／dy 可能存成 Int 或 Float，兩種都收；其他欄位讀錯型別就用預設值 */
        fun load(p: SharedPreferences): CapsuleStyle {
            val all = p.all
            fun int(k: String, d: Int) = (all[k] as? Number)?.toInt() ?: d
            return CapsuleStyle(
                heightDp = int(K_HEIGHT, DEF_HEIGHT).let { if (it == 0) 0 else it.coerceIn(HEIGHT_RANGE) },
                minWidthDp = int(K_MIN_W, DEF_MIN_WIDTH).coerceIn(MIN_WIDTH_RANGE),
                maxWidthDp = int(K_MAX_W, DEF_MAX_WIDTH).coerceIn(MAX_WIDTH_RANGE),
                textSp = ((all[K_TEXT] as? Number)?.toFloat() ?: DEF_TEXT_SP).coerceIn(TEXT_RANGE),
                gapDp = int(K_GAP, DEF_GAP).coerceIn(GAP_RANGE),
                dx = int(K_DX, DEF_DX).coerceIn(DX_RANGE),
                dy = int(K_DY, DEF_DY).coerceIn(DY_RANGE),
                drag = all[K_DRAG] as? Boolean ?: false,
            )
        }
    }
}
