package io.github.bytejuno.theta.plugin.coloros.hook

import android.content.Intent
import com.oplus.infocollection.data.CollectionStartInfo
import org.junit.Assert.*
import org.junit.Test

class WakeupPayloadTest {
    @Test
    fun assistantPackageAndChatNamesAreNotWakeupSignals() {
        val pkg = "com.heytap.speechassist"
        for (name in listOf("MainActivity", "HomeActivity", "AIChatActivity", "VoiceDialog", "SpeechDetail")) {
            assertFalse(BreenoActivityPolicy.shouldIntercept("$pkg.$name", null))
        }
        assertFalse(BreenoActivityPolicy.shouldIntercept("$pkg.settings.Home", Intent.ACTION_VOICE_COMMAND))
        assertFalse(BreenoActivityPolicy.shouldIntercept("$pkg.aichat.WakeupActivity", Intent.ACTION_MAIN))
        assertTrue(BreenoActivityPolicy.shouldIntercept("$pkg.Entry", Intent.ACTION_VOICE_COMMAND))
        assertTrue(BreenoActivityPolicy.shouldIntercept("$pkg.Entry", "android.intent.action.VOICE_ASSIST"))
    }

    @Test
    fun preferTranscriptAndKeepLongOrStyledText() {
        assertEquals("语音", WakeupText.voice { if (it == "asr_text") StringBuilder(" 语音 ") else "other" })
        assertEquals("草稿", WakeupText.voice { if (it == Intent.EXTRA_TEXT) "草稿" else error("bad extra") })
        assertEquals(2000, WakeupText.voice { "文".repeat(2100) }?.length)
        assertEquals(4000, WakeupText.screen { "图".repeat(4100) }?.length)
    }

    @Test
    fun onlyCollectScreenWithTwoFingerMetadataQualifies() {
        assertTrue(DirectGesture.isCollectActivity("com.coloros.directui.ui.CollectInfoActivity"))
        assertFalse(DirectGesture.isCollectActivity("com.coloros.colordirectservice.DirectScreenActivity"))
        for (bad in listOf("{", "{}", """{"fingerTrigger":true}""",
            """{"fingerTrigger":false,"touchInfo":{"fingerCount":2}}""",
            """{"fingerTrigger":true,"touchInfo":{"fingerCount":1}}""")) {
            assertNull(DirectGesture.parse(bad) { "text alone is not a gesture" })
        }
        val gesture = """{"fingerTrigger":true,"touchInfo":{"fingerCount":2}}"""
        assertEquals(gesture, DirectGesture.extensionFrom(CollectionStartInfo(gesture)))
        assertNull(DirectGesture.extensionFrom(object { fun getDirectExt() = gesture }))
        assertEquals(DirectGesture(null), DirectGesture.parse(gesture) { null })
        assertEquals(DirectGesture("屏幕"), DirectGesture.parse(gesture) { if (it == "ocr_text") "屏幕" else null })
        val nested = """{"fingerTrigger":true,"touchInfo":{"fingerCount":2},"direct_text":"摘录"}"""
        assertEquals(DirectGesture("摘录"), DirectGesture.parse(nested) { null })
    }
}
