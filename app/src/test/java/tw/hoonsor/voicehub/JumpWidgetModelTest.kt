package tw.hoonsor.voicehub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.bridge.JumpWidgetModel
import tw.hoonsor.voicehub.bridge.JumpWidgetModel.Block
import tw.hoonsor.voicehub.bridge.JumpWidgetModel.Snapshot
import tw.hoonsor.voicehub.bridge.SessionJump.Failure
import tw.hoonsor.voicehub.bridge.SessionJump.Item
import java.time.ZoneId

/** v0.51.0 桌面小工具「暱稱按鈕」（F48）：挑按鈕、排序、存檔、標題列文字。資料全部虛構。 */
class JumpWidgetModelTest {
    private fun item(id: String, title: String, vararg aliases: String, status: String = "idle", starred: Boolean = false, at: Long = 0) =
        Item(id, title, "", status, "desktop", at, starred, aliases.toList())

    /** 20 筆虛構對話：14 筆有暱稱，其中 3 筆電腦上沒在跑 */
    private val items = listOf(
        item("local_01", "鍵盤巨集重寫", "鍵盤", starred = true, at = 900),
        item("local_02", "鍵盤配列研究", at = 950),
        item("local_03", "語音總控對話跳轉", "跳轉", "總控", at = 990),
        item("local_04", "備份腳本整理", "備份", status = "closed", at = 100),
        item("local_05", "每日備份演練", starred = true, at = 200),
        item("local_06", "海報工坊風格卡", "海報", status = "busy", at = 980),
        item("local_07", "影片工廠旁白", "影片", at = 300),
        item("local_08", "MOD 指令總表", "MOD", starred = true, at = 400),
        item("local_09", "模組庫回收", "模組", at = 500),
        item("local_10", "簡報樣板庫", "簡報", status = "waiting", at = 600),
        item("local_11", "劇情標竿第二輪", at = 610),
        item("local_12", "快速跳轉 M4", "  ", "跳轉工具", at = 620),
        item("local_13", "開機常駐服務", "常駐", status = "closed", at = 630),
        item("local_14", "夜間精進檢討", at = 640),
        item("local_15", "函釋 RAG 切塊", "函釋", at = 650),
        item("local_16", "爬蟲大師節流", at = 660),
        item("local_17", "3D 列印支架", "列印", status = "closed", at = 670),
        item("local_18", "嘴炮輸入法打包", "輸入法", at = 680),
        item("local_19", "專案儀表板", at = 690),
        item("cli:20", "命令列對話", "CLI", at = 720),
    )
    private val tpe = ZoneId.of("Asia/Taipei")
    /** 2026-12-27 08:12（台北） */
    private val t0 = 1_798_330_320_000L

    @Test fun picksOnlyAliasedAndRunning() {
        val b = JumpWidgetModel.pick(items)
        assertEquals(11, b.size)
        assertTrue(b.none { it.id in setOf("local_04", "local_13", "local_17") })       // 電腦上沒在跑
        assertTrue(b.none { it.id in setOf("local_02", "local_05", "local_11") })       // 沒暱稱
        assertEquals("跳轉", b.first { it.id == "local_03" }.alias)                       // 多個暱稱用第一個
        assertEquals("跳轉工具", b.first { it.id == "local_12" }.alias)                   // 空白暱稱跳過
    }

    @Test fun orderIsStableStarredFirstThenAlias() {
        val b = JumpWidgetModel.pick(items)
        assertEquals(listOf("local_08", "local_01"), b.take(2).map { it.id })           // 釘選：mod、鍵盤
        // 最近活動變了，順序不變
        val moved = items.map { if (it.id == "local_07") it.copy(lastActivity = 99_999) else it }
        assertEquals(b.map { it.id }, JumpWidgetModel.pick(moved).map { it.id })
        assertEquals(b.map { it.id }, JumpWidgetModel.pick(items.reversed()).map { it.id })
    }

    @Test fun blockedButtonHidesUntilActivityChangesOrExpires() {
        var s = JumpWidgetModel.onList(Snapshot(), items, t0)
        assertEquals(11, s.buttons.size)
        s = JumpWidgetModel.block(s, "local_09", t0)
        assertTrue(s.buttons.none { it.id == "local_09" })
        // 下一次自動更新：活動時間沒變，還是不列
        s = JumpWidgetModel.onList(s, items, t0 + 60_000)
        assertTrue(s.buttons.none { it.id == "local_09" })
        assertEquals(setOf("local_09"), s.blocked.keys)
        // 對話有新的活動：重新列出來，記號清掉
        val active = items.map { if (it.id == "local_09") it.copy(lastActivity = 501) else it }
        val again = JumpWidgetModel.onList(s, active, t0 + 120_000)
        assertTrue(again.buttons.any { it.id == "local_09" })
        assertTrue(again.blocked.isEmpty())
        // 放超過一天：重新列出來
        val later = JumpWidgetModel.onList(s, items, t0 + JumpWidgetModel.BLOCK_TTL_MS + 1)
        assertTrue(later.buttons.any { it.id == "local_09" })
        // 手動重新整理：記號清掉
        assertTrue(JumpWidgetModel.onList(JumpWidgetModel.clearBlocks(s), items, t0 + 1).buttons.any { it.id == "local_09" })
    }

    @Test fun blockForgetsSessionsNoLongerListed() {
        val s = JumpWidgetModel.block(JumpWidgetModel.onList(Snapshot(), items, t0), "local_09", t0)
        val gone = JumpWidgetModel.onList(s, items.filter { it.id != "local_09" }, t0 + 1)
        assertTrue(gone.blocked.isEmpty())
    }

    @Test fun failureKeepsButtons() {
        val ok = JumpWidgetModel.onList(Snapshot(), items, t0)
        val bad = JumpWidgetModel.onFailure(ok, Failure.OFFLINE)
        assertEquals(ok.buttons, bad.buttons)
        assertEquals(t0, bad.fetchedAtMs)
        assertEquals("OFFLINE", bad.failure)
        // 之後成功：原因清掉
        assertNull(JumpWidgetModel.onList(bad, items, t0 + 5).failure)
    }

    @Test fun headerText() {
        val ok = JumpWidgetModel.onList(Snapshot(), items, t0)
        val now = t0 + 40 * 60_000
        assertEquals(JumpWidgetModel.Header("08:12 更新", false), JumpWidgetModel.header(ok, now, tpe))
        assertEquals(JumpWidgetModel.Header("連不到電腦 A · 08:12 的清單", true), JumpWidgetModel.header(JumpWidgetModel.onFailure(ok, Failure.OFFLINE), now, tpe))
        assertEquals("語音總機拒絕連線 · 08:12 的清單", JumpWidgetModel.header(JumpWidgetModel.onFailure(ok, Failure.FORBIDDEN), now, tpe).text)
        assertEquals("語音總機回應異常 · 08:12 的清單", JumpWidgetModel.header(JumpWidgetModel.onFailure(ok, Failure.HTTP), now, tpe).text)
        // 隔天：帶日期
        assertEquals("連不到電腦 A · 12/27 08:12 的清單", JumpWidgetModel.header(JumpWidgetModel.onFailure(ok, Failure.OFFLINE), t0 + 20 * 3_600_000, tpe).text)
        // 從來沒讀到過
        assertEquals(JumpWidgetModel.Header("還沒讀到清單", false), JumpWidgetModel.header(Snapshot(), now, tpe))
        assertEquals(JumpWidgetModel.Header("連不到電腦 A", true), JumpWidgetModel.header(JumpWidgetModel.onFailure(Snapshot(), Failure.OFFLINE), now, tpe))
        assertEquals("更新中…", JumpWidgetModel.header(ok, now, tpe, refreshing = true).text)
    }

    @Test fun emptyText() {
        assertNull(JumpWidgetModel.emptyText(JumpWidgetModel.onList(Snapshot(), items, t0)))
        assertTrue(JumpWidgetModel.emptyText(Snapshot())!!.startsWith("正在讀取"))
        assertTrue(JumpWidgetModel.emptyText(JumpWidgetModel.onFailure(Snapshot(), Failure.OFFLINE))!!.startsWith("連不到電腦 A"))
        val none = JumpWidgetModel.onList(Snapshot(), items.filter { it.aliases.isEmpty() }, t0)
        assertTrue(JumpWidgetModel.emptyText(none)!!.startsWith("沒有手機開得了的暱稱"))
    }

    @Test fun encodeDecodeRoundTrip() {
        val s = JumpWidgetModel.onFailure(JumpWidgetModel.block(JumpWidgetModel.onList(Snapshot(), items, t0), "local_09", t0 + 7), Failure.OFFLINE)
        val back = JumpWidgetModel.decode(JumpWidgetModel.encode(s))
        assertEquals(s, back)
        assertEquals(Block(500, t0 + 7), back.blocked["local_09"])
        // 存檔裡不能有對話標題
        val raw = JumpWidgetModel.encode(s)
        assertFalse(items.any { it.title in raw })
    }

    @Test fun decodeGarbageIsEmpty() {
        assertEquals(Snapshot(), JumpWidgetModel.decode(null))
        assertEquals(Snapshot(), JumpWidgetModel.decode("不是 JSON"))
        assertEquals(Snapshot(), JumpWidgetModel.decode("{\"buttons\":[{\"id\":\"\",\"alias\":\"x\"},7]}"))
    }
}
