package tw.hoonsor.voicehub

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.voice.VolumeBinding
import tw.hoonsor.voicehub.voice.VolumeBindings
import tw.hoonsor.voicehub.voice.VolumeGestureDetector
import tw.hoonsor.voicehub.voice.VolumeGestureDispatcher
import tw.hoonsor.voicehub.voice.VolumePattern
import tw.hoonsor.voicehub.voice.VolumeSpeed

/** 音量鍵快捷動作：4 下的時間放寬、多組偵測互不誤判、設定存取與重複檢查 */
class VolumeBindingsTest {
    private fun dispatcher(speed: VolumeSpeed = VolumeSpeed.FAST) = VolumeGestureDispatcher.of(
        listOf("assistant" to VolumePattern.UP_DOWN_UP, "quick" to VolumePattern.UP2_DOWN2),
        speed,
    )

    /** 依序按下（dirs：+1 加、-1 減），每一下間隔 stepMs；回傳每一下的比對結果 */
    private fun <K> press(d: VolumeGestureDispatcher<K>, start: Int, dirs: List<Int>, stepMs: Long = 300, t0: Long = 0): List<VolumeGestureDispatcher.Match<K>?> {
        var v = start
        return dirs.mapIndexed { i, dir -> d.feed(v, v + dir, t0 + i * stepMs).also { v += dir } }
    }

    @Test fun fourStepTimeLimitScalesWithSteps() {
        assertEquals(2000, VolumeGestureDetector.totalFor(2000, 3))
        assertEquals(2666, VolumeGestureDetector.totalFor(2000, 4))
        assertEquals(6666, VolumeGestureDetector.totalFor(5000, 4))
        assertEquals(2666, VolumeGestureDetector(VolumePattern.UP2_DOWN2, VolumeSpeed.FAST).limitMs)
        assertEquals(2000, VolumeGestureDetector(VolumePattern.UP_DOWN_UP, VolumeSpeed.FAST).limitMs)
    }

    @Test fun up2Down2MatchesWithinScaledWindow() {
        // 每下間隔 800ms，總共 2.4 秒：超過 3 下的 2 秒，但在 4 下放寬後的 2.66 秒內
        val d = VolumeGestureDetector(VolumePattern.UP2_DOWN2, VolumeSpeed.FAST)
        assertNull(d.feed(5, 6, 0)); assertNull(d.feed(6, 7, 800)); assertNull(d.feed(7, 6, 1600))
        assertEquals(5, d.feed(6, 5, 2400))
    }

    @Test fun up2Down2TooSlowOverallDoesNotMatch() {
        val d = VolumeGestureDetector(VolumePattern.UP2_DOWN2, VolumeSpeed.FAST)
        d.feed(5, 6, 0); d.feed(6, 7, 890); d.feed(7, 6, 1780)
        assertNull(d.feed(6, 5, 2670)) // 2.67 秒 > 2.666 秒
    }

    @Test fun upDownUpOnlyTriggersAssistant() {
        val r = press(dispatcher(), 5, listOf(1, -1, 1))
        assertNull(r[0]); assertNull(r[1])
        assertEquals("assistant", r[2]?.key)
        assertEquals(5, r[2]?.original)
    }

    @Test fun up2Down2OnlyTriggersShortcut() {
        val r = press(dispatcher(), 5, listOf(1, 1, -1, -1))
        assertTrue(r.take(3).all { it == null })
        assertEquals("quick", r[3]?.key)
        assertEquals(VolumePattern.UP2_DOWN2.steps, r[3]?.steps)
        assertEquals(5, r[3]?.original)
    }

    @Test fun matchClearsAllDetectorsSoTailDoesNotTriggerOther() {
        // 加加減減 成功後緊接著 加：剩下的「減、加」不能跟前面的湊成 加減加
        val d = dispatcher()
        val r = press(d, 5, listOf(1, 1, -1, -1, 1))
        assertEquals("quick", r[3]?.key)
        assertNull(r[4])
        // 加減加 成功後再 加減：不能拿最後的「加」湊成 加加減減
        val d2 = dispatcher()
        val r2 = press(d2, 5, listOf(1, -1, 1, 1, -1, -1))
        assertEquals("assistant", r2[2]?.key)
        assertNull(r2[3]); assertNull(r2[4]); assertNull(r2[5]) // 清空後只剩 加減減，湊不成 4 下
    }

    @Test fun noPatternIsPrefixSuffixOrInfixOfAnother() {
        // 任兩個不同按法：A 的按法裡不能出現完整的 B（否則按 A 會順便觸發 B）
        val all = VolumePattern.entries
        for (a in all) for (b in all) {
            if (a == b) continue
            val inside = a.steps.windowed(b.steps.size).any { it == b.steps }
            assertTrue("${a.label} 含有 ${b.label}", !inside)
        }
    }

    @Test fun everyPairDispatchesToItsOwnKey() {
        val all = VolumePattern.entries
        for (a in all) for (b in all) {
            if (a == b) continue
            val d = VolumeGestureDispatcher.of(listOf("A" to a, "B" to b), VolumeSpeed.FAST)
            val r = press(d, 50, a.steps)
            assertEquals("${a.label} vs ${b.label}", "A", r.last()?.key)
            assertTrue(r.dropLast(1).all { it == null })
        }
    }

    @Test fun duplicatePatternFirstEntryWins() {
        val d = VolumeGestureDispatcher.of(listOf("assistant" to VolumePattern.UP2_DOWN2, "quick" to VolumePattern.UP2_DOWN2), VolumeSpeed.FAST)
        assertEquals("assistant", press(d, 5, listOf(1, 1, -1, -1)).last()?.key)
    }

    @Test fun observedBroadcastReconstructsMissedStepForAll() {
        // 慢速（藍牙耳機）：第 2 下「加」被合併掉，只收到 加（5→6）、減（7→6）、減（6→5）
        val d = dispatcher(VolumeSpeed.SLOW)
        d.sync(5)
        assertNull(d.feedObserved(5, 6, 0))
        assertNull(d.feedObserved(7, 6, 2000))
        assertEquals("quick", d.feedObserved(6, 5, 3000)?.key)
    }

    @Test fun emptyDispatcherNeverMatches() {
        val d = VolumeGestureDispatcher.of<String>(emptyList(), VolumeSpeed.FAST)
        assertTrue(d.isEmpty)
        assertTrue(press(d, 5, listOf(1, -1, 1)).all { it == null })
    }

    @Test fun serializeRoundTripAndSkipsBroken() {
        val b = VolumeBinding("id1", "UP2_DOWN2", "tw.hoonsor.ideanote", "interview_quick_toggle", JSONObject(), true, "靈感筆記", "快速訪談錄音")
        val back = VolumeBindings.parse(VolumeBindings.serialize(listOf(b)))
        assertEquals(1, back.size)
        assertEquals(b.pattern, back[0].pattern)
        assertEquals(b.target, back[0].target)
        assertEquals("靈感筆記 快速訪談錄音", back[0].displayName)
        // 按法不認得、沒有動作的都略過；壞掉的 JSON 回空清單
        val raw = """[{"id":"a","pattern":"NOPE","target":"x","action":"y"},{"id":"b","pattern":"UP3","target":"x","action":""}]"""
        assertTrue(VolumeBindings.parse(raw).isEmpty())
        assertTrue(VolumeBindings.parse("not json").isEmpty())
        assertTrue(VolumeBindings.parse("").isEmpty())
    }

    @Test fun conflictWithAssistantAndOtherBindings() {
        val quick = VolumeBinding("q", "UP2_DOWN2", "tw.hoonsor.ideanote", "interview_quick_toggle", appLabel = "靈感筆記", actionTitle = "快速訪談錄音")
        val list = listOf(quick)
        assertNotNull(VolumeBindings.conflict("UP_DOWN_UP", "UP_DOWN_UP", list, null))
        assertNotNull(VolumeBindings.conflict("UP2_DOWN2", "UP_DOWN_UP", list, null))
        assertNull(VolumeBindings.conflict("UP2_DOWN2", "UP_DOWN_UP", list, "q")) // 編輯自己那一組
        assertNull(VolumeBindings.conflict("DOWN3", "UP_DOWN_UP", list, null))
        assertNotNull(VolumeBindings.conflict("", "UP_DOWN_UP", list, null))
        // 停用的組也佔用按法
        assertNotNull(VolumeBindings.conflict("UP2_DOWN2", "UP_DOWN_UP", listOf(quick.copy(enabled = false)), null))
        assertEquals(quick, VolumeBindings.takenBy("UP2_DOWN2", list))
        assertNull(VolumeBindings.takenBy("UP3", list))
    }

    @Test fun defaultsPreferIdeanoteAndUp2Down2() {
        assertEquals(VolumePattern.UP2_DOWN2, VolumeBindings.defaultPattern("UP_DOWN_UP", emptyList()))
        // 加加減減被叫出語音總控用掉：改選第一個沒人用的
        assertEquals(VolumePattern.UP_DOWN_UP, VolumeBindings.defaultPattern("UP2_DOWN2", emptyList()))
        assertEquals("tw.hoonsor.ideanote", VolumeBindings.defaultTarget(listOf("tw.hoonsor.ideanote.lab", "tw.hoonsor.ideanote")))
        assertEquals("tw.hoonsor.ideanote.lab", VolumeBindings.defaultTarget(listOf("tw.hoonsor.ideanote.lab")))
        assertNull(VolumeBindings.defaultTarget(listOf("tw.hoonsor.other")))
        assertEquals("加加減減", VolumePattern.UP2_DOWN2.short)
    }
}
