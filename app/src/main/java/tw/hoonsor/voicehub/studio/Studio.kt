package tw.hoonsor.voicehub.studio

import android.appwidget.AppWidgetProvider
import tw.hoonsor.voicehub.R
import tw.hoonsor.voicehub.widget.MotionStudioWidgetProvider

/**
 * 一個「工坊」：電腦 A 上選風格、說需求、看成品的網站（F53）。桌面小工具、語音小卡、完成通知都照這份設定跑。
 * 新增一個工坊的步驟與網站要提供的 API 見 docs/STUDIO_WIDGET.md。
 *
 * [key] 存檔用，定了就不要改；[noun] 做出來的東西叫什麼（影片、圖片）；[draftPage]／[donePage] 後面直接接作品編號。
 */
data class Studio(
    val key: String,
    val name: String,
    val defaultUrl: String,
    val noun: String,
    val icon: Int,
    val provider: Class<out AppWidgetProvider>,
    val example: String,
    val draftPage: String = "/draft.html?p=",
    val donePage: String = "/edit.html?p=",
)

object Studios {
    val MOTION = Studio(
        key = "motion",
        name = "動態影片工坊",
        defaultUrl = "https://desktop-5dm4edt.tail71361e.ts.net:8792",
        noun = "影片",
        icon = R.drawable.ic_studio_motion,
        provider = MotionStudioWidgetProvider::class.java,
        example = "例如：做一支圖書館週的開場，主角是一顆蘋果和一本書",
    )

    /** 順序會用來算 PendingIntent、排程的編號：只能往後加，不要插隊 */
    val ALL = listOf(MOTION)

    fun of(key: String?): Studio? = ALL.find { it.key == key }
}
