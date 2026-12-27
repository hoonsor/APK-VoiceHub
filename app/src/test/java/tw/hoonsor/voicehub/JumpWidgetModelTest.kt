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

    /** v0.51.1：清單有 remote 就照它，程式在跑但沒開 Remote Control 的不列 */
    @Test fun picksByRemoteWhenListHasIt() {
        val withRemote = items.map { it.copy(remote = it.status != "closed" && it.id !in setOf("local_07", "local_10")) }
        val b = JumpWidgetModel.pick(withRemote)
        assertEquals(9, b.size)
        assertTrue(b.none { it.id in setOf("local_07", "local_10") })                    // 在跑但沒開 Remote Control
        assertTrue(b.none { it.id in setOf("local_04", "local_13", "local_17") })
        // 舊版語音總機（沒有欄位）：跟原本一樣 11 顆，local_07、local_10 會先列出來
        assertEquals(11, JumpWidgetModel.pick(items).size)
    }

    @Test fun remoteFieldOverridesBlockMark() {
        // 點了開不了 → 拿掉並記下來
        var s = JumpWidgetModel.onList(Snapshot(), items, t0)
        s = JumpWidgetModel.block(s, "local_07", t0 + 1000)
        assertTrue(s.buttons.none { it.id == "local_07" })
        // 舊版語音總機：活動時間沒變，記號還算數
        assertTrue(JumpWidgetModel.onList(s, items, t0 + 2000).buttons.none { it.id == "local_07" })
        // 新版說開得了：馬上列回來，記號清掉
        val on = JumpWidgetModel.onList(s, items.map { it.copy(remote = it.status != "closed") }, t0 + 2000)
        assertTrue(on.buttons.any { it.id == "local_07" })
        assertTrue(on.blocked.isEmpty())
        // 新版說開不了：不列，也不用記號
        val off = JumpWidgetModel.onList(s, items.map { it.copy(remote = it.status != "closed" && it.id != "local_07") }, t0 + 2000)
        assertTrue(off.buttons.none { it.id == "local_07" })
        assertTrue(off.blocked.isEmpty())
        // 只有部分項目帶欄位（不該發生，但不能壞）：沒帶的照舊規則
        val mixed = JumpWidgetModel.onList(s, items.map { if (it.id == "local_01") it.copy(remote = false) else it }, t0 + 2000)
        assertTrue(mixed.buttons.none { it.id in setOf("local_01", "local_07") })
        assertEquals(setOf("local_07"), mixed.blocked.keys)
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

    @Test fun sourceDefaultsToClaudeAndSurvivesSave() {
        val b = JumpWidgetModel.pick(items)
        assertTrue(b.all { it.source == "claude" })
        // 之後有第二種來源：存檔讀回來不變
        val mixed = JumpWidgetModel.pick(items.map { if (it.id == "local_07") it.copy(source = "antigravity") else it })
        val back = JumpWidgetModel.decode(JumpWidgetModel.encode(Snapshot(mixed, t0)))
        assertEquals("antigravity", back.buttons.first { it.id == "local_07" }.source)
        // 舊版存檔沒有來源欄位：當成 Claude
        assertEquals("claude", JumpWidgetModel.decode("{\"buttons\":[{\"id\":\"a\",\"alias\":\"x\"}]}").buttons.single().source)
    }

    @Test fun sectionsGroupBySourceClaudeFirst() {
        val b = JumpWidgetModel.pick(items)
        // 目前只有一個區塊，順序跟 pick 一樣
        assertEquals(listOf("claude"), JumpWidgetModel.sections(b).map { it.source })
        assertEquals(b, JumpWidgetModel.sections(b).single().buttons)
        assertTrue(JumpWidgetModel.sections(emptyList()).isEmpty())
        // 兩種來源：Claude 在前，各自一塊
        val mixed = JumpWidgetModel.pick(items.map { if (it.id in setOf("local_07", "local_01")) it.copy(source = "antigravity") else it })
        val secs = JumpWidgetModel.sections(mixed)
        assertEquals(listOf("claude", "antigravity"), secs.map { it.source })
        assertEquals(listOf(9, 2), secs.map { it.buttons.size })
        assertEquals("Claude", JumpWidgetModel.sourceName("claude"))
        assertEquals("Antigravity", JumpWidgetModel.sourceName("antigravity"))
    }

    @Test fun linesChunkByColumnsWithTitleFromSecondSection() {
        val b = JumpWidgetModel.pick(items)                                              // 11 顆
        val one = JumpWidgetModel.lines(b, 4)
        assertEquals(listOf(4, 4, 3), one.map { (it as JumpWidgetModel.Line.Buttons).buttons.size })   // 第一個區塊沒有標題列
        assertEquals(11, JumpWidgetModel.lines(b, 0).size)                               // 欄數最少 1
        val mixed = JumpWidgetModel.pick(items.map { if (it.id in setOf("local_07", "local_01")) it.copy(source = "antigravity") else it })
        val two = JumpWidgetModel.lines(mixed, 4)
        assertEquals(5, two.size)                                                        // 4+4+1、標題、2
        assertEquals(JumpWidgetModel.Line.Title("antigravity"), two[3])
        assertEquals(2, (two[4] as JumpWidgetModel.Line.Buttons).buttons.size)
        assertTrue(JumpWidgetModel.lines(emptyList(), 4).isEmpty())
    }

    @Test fun compactHeaderIsShort() {
        val zone = ZoneId.of("Asia/Taipei")
        val ok = Snapshot(JumpWidgetModel.pick(items), t0)
        val full = JumpWidgetModel.header(ok, t0, zone)
        val short = JumpWidgetModel.header(ok, t0, zone, compact = true)
        assertEquals(full.text.removeSuffix(" 更新"), short.text)
        assertFalse(short.warn)
        val down = JumpWidgetModel.header(JumpWidgetModel.onFailure(ok, Failure.OFFLINE), t0, zone, compact = true)
        assertTrue(down.warn && down.text.startsWith("斷線 "))
        assertEquals("斷線", JumpWidgetModel.header(JumpWidgetModel.onFailure(Snapshot(), Failure.OFFLINE), t0, zone, compact = true).text)
        assertEquals("更新中…", JumpWidgetModel.header(ok, t0, zone, refreshing = true, compact = true).text)
    }

    @Test fun columnsFromWidth() {
        assertEquals(4, JumpWidgetModel.columns(0))        // 桌面沒給寬度
        assertEquals(1, JumpWidgetModel.columns(90))
        assertEquals(2, JumpWidgetModel.columns(180))
        assertEquals(4, JumpWidgetModel.columns(380))
        assertEquals(8, JumpWidgetModel.columns(2000))
    }

    @Test fun decodeGarbageIsEmpty() {
        assertEquals(Snapshot(), JumpWidgetModel.decode(null))
        assertEquals(Snapshot(), JumpWidgetModel.decode("不是 JSON"))
        assertEquals(Snapshot(), JumpWidgetModel.decode("{\"buttons\":[{\"id\":\"\",\"alias\":\"x\"},7]}"))
    }
}
