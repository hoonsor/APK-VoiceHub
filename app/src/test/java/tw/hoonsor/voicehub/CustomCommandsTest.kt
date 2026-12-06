package tw.hoonsor.voicehub

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.command.CustomCommand
import tw.hoonsor.voicehub.command.CustomCommands

class CustomCommandsTest {
    private val list = listOf(
        CustomCommand("a", listOf("上班模式", "我要上班了"), "tw.hoonsor.soundflow", "profile_apply", JSONObject().put("name", "上班")),
        CustomCommand("b", listOf("睡覺"), "tw.hoonsor.voicehub", "flashlight_set", JSONObject().put("on", false), enabled = false),
    )

    @Test fun exactMatchIgnoringPoliteWords() {
        assertEquals("a", CustomCommands.match("上班模式。", list)?.id)
        assertEquals("a", CustomCommands.match("幫我上班模式一下", list)?.id)
        assertEquals("a", CustomCommands.match("請 我要上班了吧", list)?.id)
    }

    @Test fun noPartialOrDisabledMatch() {
        assertNull(CustomCommands.match("我覺得上班模式很好用", list))
        assertNull(CustomCommands.match("上班", list))
        assertNull(CustomCommands.match("睡覺", list)) // 停用中
        assertNull(CustomCommands.match("請", list))
    }

    @Test fun roundTripAndValidation() {
        val back = CustomCommands.parse(CustomCommands.serialize(list))
        assertEquals(2, back.size)
        assertEquals("上班", back[0].params.getString("name"))
        assertFalse(back[1].enabled)
        assertTrue(CustomCommands.parse("壞掉的").isEmpty())
        assertEquals(listOf("上班模式", "開工"), CustomCommands.splitPhrases("上班模式、開工，上班模式"))
        assertTrue(CustomCommands.phraseTooShort("幫我開"))
        assertEquals(listOf("上班模式"), CustomCommands.duplicates(listOf("上班模式", "新說法"), list, exceptId = "b"))
        assertTrue(CustomCommands.duplicates(listOf("上班模式"), list, exceptId = "a").isEmpty())
        assertEquals(30, CustomCommands.coerce("integer", " 30 "))
        assertEquals(true, CustomCommands.coerce("boolean", "開"))
        assertNull(CustomCommands.coerce("integer", "三十"))
    }
}
