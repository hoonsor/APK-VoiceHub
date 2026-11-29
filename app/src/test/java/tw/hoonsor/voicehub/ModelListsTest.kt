package tw.hoonsor.voicehub

import org.junit.Assert.assertEquals
import org.junit.Test
import tw.hoonsor.backup.AutoBackup
import tw.hoonsor.voicehub.ui.ModelLists

class ModelListsTest {
    private val groq = listOf(
        "whisper-large-v3", "whisper-large-v3-turbo", "openai/gpt-oss-120b", "llama-3.1-8b-instant",
        "meta-llama/llama-guard-4-12b", "playai-tts", "groq/compound", "llama-3.1-8b-instant",
    )

    @Test fun sttOnlyWhisper() {
        assertEquals(listOf("whisper-large-v3", "whisper-large-v3-turbo"), ModelLists.forStt(groq))
    }

    @Test fun chatDropsSpeechAndGuardAndDuplicates() {
        assertEquals(listOf("groq/compound", "llama-3.1-8b-instant", "openai/gpt-oss-120b"), ModelLists.forChat(groq))
    }

    @Test fun treeLabelReadable() {
        assertEquals("內部儲存空間/Dropbox/備份/", AutoBackup.treeLabel("primary:Dropbox/備份"))
        assertEquals("內部儲存空間/", AutoBackup.treeLabel("primary:"))
        assertEquals("1A2B-3C4D/Backup/", AutoBackup.treeLabel("1A2B-3C4D:Backup"))
    }
}
