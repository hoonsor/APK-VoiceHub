package tw.hoonsor.voicehub.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import tw.hoonsor.voicehub.ui.theme.C

/** 依用途過濾服務回傳的模型清單（純邏輯，ModelListsTest） */
object ModelLists {
    private val notChat = Regex("(?i)whisper|tts|guard|orpheus|playai|embed|moderation|transcribe|audio|image|dall-e|rerank")

    /** 語音轉文字：Whisper 類 */
    fun forStt(ids: List<String>): List<String> = ids.filter { it.contains("whisper", ignoreCase = true) || it.contains("transcribe", ignoreCase = true) }.distinct().sorted()

    /** 對話（主力、備援）：拿掉語音、圖片、安全過濾、向量等非對話模型 */
    fun forChat(ids: List<String>): List<String> = ids.filterNot { notChat.containsMatchIn(it) }.distinct().sorted()
}

/**
 * 模型欄位：可以照舊手動輸入；按過「測試」拿到模型清單後，下面多一個「從清單選」，
 * 點了跳出下拉選單，選了直接填進欄位（還要按「儲存」或「測試」才會存）。
 */
@Composable
fun ModelField(label: String, value: String, onChange: (String) -> Unit, options: List<String>) {
    var open by remember { mutableStateOf(false) }
    Column {
        Field(label, value, onChange)
        if (options.isNotEmpty()) {
            val missing = value.isNotBlank() && value !in options
            Box(Modifier.padding(top = 6.dp)) {
                OutlineButton(if (missing) "目前的模型不在清單裡，從清單選（${options.size} 個）" else "從清單選（${options.size} 個）") { open = true }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.heightIn(max = 420.dp)) {
                    options.forEach { id ->
                        DropdownMenuItem(
                            text = { Text((if (id == value) "✓ " else "") + id, color = if (id == value) C.accent else C.text, style = MaterialTheme.typography.bodyLarge) },
                            onClick = { onChange(id); open = false },
                        )
                    }
                }
            }
        }
    }
}
