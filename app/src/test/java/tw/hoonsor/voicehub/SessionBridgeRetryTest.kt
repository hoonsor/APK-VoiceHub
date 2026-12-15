package tw.hoonsor.voicehub

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.hoonsor.voicehub.bridge.SessionBridgeClient
import tw.hoonsor.voicehub.bridge.SessionBridgeTrigger

/** 短期記憶：剛問完電腦 A 之後的重問句型（v0.40.1） */
class SessionBridgeRetryTest {
    @Test fun retryPhrases() {
        listOf(
            "現在可以回覆我了嗎？", "好了嗎", "好了沒", "結果呢", "再問一次", "然後呢", "現在呢",
            "那現在呢", "有回應了嗎", "它回了嗎", "可以了嗎", "再試一次", "重新問一次", "怎麼樣了",
        ).forEach { assertTrue(it, SessionBridgeTrigger.isRetry(it)) }
    }

    @Test fun notRetry() {
        listOf(
            "好了嗎，幫我定明天七點的鬧鐘", "好", "現在幾點", "再加五分鐘", "結果是什麼意思",
            "切換至模組視窗告訴我現在的狀況", "打開鬧鐘", "",
        ).forEach { assertFalse(it, SessionBridgeTrigger.isRetry(it)) }
    }

    @Test fun transportSpeechIsKeptForAi() {
        assertTrue(SessionBridgeClient.isTransportSpeech(SessionBridgeClient.SENT_NO_REPLY_SPEECH))
        assertTrue(SessionBridgeClient.isTransportSpeech(SessionBridgeClient.OFFLINE_SPEECH))
        assertFalse(SessionBridgeClient.isTransportSpeech("「喚醒動作測試調試」閒置中，最新回應：…"))
    }
}
