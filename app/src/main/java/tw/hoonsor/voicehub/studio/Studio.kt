package tw.hoonsor.voicehub.studio

import android.appwidget.AppWidgetProvider
import tw.hoonsor.voicehub.R
import tw.hoonsor.voicehub.widget.DeckStudioWidgetProvider
import tw.hoonsor.voicehub.widget.ImageStudioWidgetProvider
import tw.hoonsor.voicehub.widget.MotionStudioWidgetProvider

/**
 * 一個「工坊」：電腦 A 上選風格、說需求、看成品的網站（F53）。桌面小工具、語音小卡、完成通知都照這份設定跑。
 * 新增一個工坊的步驟與網站要提供的 API 見 docs/STUDIO_WIDGET.md。
 *
 * [key] 存檔用，定了就不要改；[noun] 做出來的東西叫什麼（影片、圖片）；[draftPage]／[donePage] 後面直接接作品編號。
 * [ratios] 只有一種時小卡不顯示比例；[draftTime] 送出後告訴倬草稿大約多久。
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
    val ratios: List<Ratio> = listOf(Ratio.LANDSCAPE, Ratio.PORTRAIT),
    val draftTime: String = "大約兩分鐘",
)

/** [wire] 送給網站的 ratio 值 */
enum class Ratio(val label: String, val wire: String) { LANDSCAPE("橫式", "landscape"), PORTRAIT("直式", "portrait"), SQUARE("方形", "square") }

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

    val DECK = Studio(
        key = "deck",
        name = "簡報工坊",
        defaultUrl = "https://desktop-5dm4edt.tail71361e.ts.net:8796",
        noun = "簡報",
        icon = R.drawable.ic_studio_deck,
        provider = DeckStudioWidgetProvider::class.java,
        example = "例如：做一份教師請假規定宣導簡報，給全校老師看，重點是請假三步驟",
        ratios = listOf(Ratio.LANDSCAPE), // 73 號的樣板都是 16:9
        draftTime = "大約一分鐘",
    )

    val IMAGE = Studio(
        key = "image",
        name = "產圖風格工坊",
        defaultUrl = "https://desktop-5dm4edt.tail71361e.ts.net:8794",
        noun = "圖片",
        icon = R.drawable.ic_studio_image,
        provider = ImageStudioWidgetProvider::class.java,
        example = "例如：校慶園遊會，學生在攤位前開心地吃東西",
        ratios = listOf(Ratio.SQUARE, Ratio.LANDSCAPE, Ratio.PORTRAIT),
        draftTime = "有 4 格，大約兩分鐘",
    )

    /** 順序會用來算 PendingIntent、排程的編號：只能往後加，不要插隊 */
    val ALL = listOf(MOTION, DECK, IMAGE)

    fun of(key: String?): Studio? = ALL.find { it.key == key }
}
