package io.github.bytejuno.theta.plugin.coloros

import io.github.bytejuno.theta.plugin.coloros.hook.BreenoActivityPolicy
import io.github.bytejuno.theta.plugin.coloros.hook.ColorDirectPolicy
import io.github.bytejuno.theta.plugin.coloros.hook.PowerKeyHaptic
import io.github.bytejuno.theta.plugin.coloros.hook.SystemUiAssistantHookPolicy
import io.github.bytejuno.theta.plugin.coloros.hook.VirtualDisplayPatchPolicy
import io.github.bytejuno.theta.plugin.coloros.hook.WakeupHaptic
import io.github.bytejuno.theta.plugin.coloros.memory.ColorOsMemoryBridgeClient
import io.github.bytejuno.theta.plugin.coloros.memory.ColorOsMemoryGetTool
import io.github.bytejuno.theta.plugin.coloros.memory.ColorOsMemoryQueryEngine
import io.github.bytejuno.theta.plugin.coloros.memory.ColorOsMemorySearchTool
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolRisk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ColorOsSuiteTest {
    private val env = ToolEnv("run-1", "session-1", "call-1", false, { _, _ -> })
    private fun args(json: String) = Json.parseToJsonElement(json).jsonObject

    @Test
    fun wakeupHapticHonorsSwitchesAndOnlyFallsBackOnFailure() {
        var requests = 0
        val request = { requests++; true }
        assertEquals("plugin-off", WakeupHaptic.dispatch(false, request, request, request))
        assertEquals("system-off", WakeupHaptic.dispatch(true, { false }, request, request))
        assertEquals(0, requests)
        assertEquals("touch-requested", WakeupHaptic.dispatch(true, { true }, request, request))
        assertEquals(1, requests)
        assertEquals("native-requested:SecurityException", WakeupHaptic.dispatch(
            true, { true }, { throw SecurityException() }, request,
        ))
        assertEquals(2, requests)
        assertEquals("failed:no-vibrator", WakeupHaptic.dispatch(true, { true }, { false }) { error("OEM") })
    }

    @Test
    fun powerKeyHapticTreatsColorOsWrapperFalseAsSuccessAndNeverVibratesTwice() {
        val wrapperCalls = mutableListOf<Pair<Int, String>>()
        val pwmCalls = mutableListOf<Pair<Int, String>>()
        class Wrapper {
            // ColorOS 17 PhoneWindowManagerWrapper returns false even though it dispatched the haptic.
            fun performHapticFeedback(effect: Int, reason: String): Boolean {
                wrapperCalls += effect to reason
                return false
            }
        }
        class PwmWithWrapper {
            private val mWrapper = Wrapper()
            fun getWrapper(): Wrapper = mWrapper
            private fun performHapticFeedback(effect: Int, reason: String) {
                pwmCalls += effect to reason
            }
        }
        class ThrowingWrapper {
            fun performHapticFeedback(effect: Int, reason: String): Boolean {
                throw IllegalStateException("wrapper failed")
            }
        }
        class PwmWithBrokenWrapper {
            private val mWrapper = ThrowingWrapper()
            fun performHapticFeedback(effect: Int, reason: String) {
                pwmCalls += effect to reason
            }
        }
        class PwmDirect {
            private fun performHapticFeedback(effect: Int, reason: String) {
                pwmCalls += effect to reason
            }
        }
        class PwmNothing

        val viaWrapper = PowerKeyHaptic.invoke(PwmWithWrapper())
        assertTrue(viaWrapper, viaWrapper.startsWith("wrapper("))
        assertEquals(1, wrapperCalls.size)
        assertEquals(PowerKeyHaptic.EFFECT_LONG_PRESS, wrapperCalls.single().first)
        assertEquals(PowerKeyHaptic.REASON, wrapperCalls.single().second)
        assertTrue("wrapper success must not double-vibrate via pwm", pwmCalls.isEmpty())

        val fallback = PowerKeyHaptic.invoke(PwmWithBrokenWrapper())
        assertTrue(fallback, fallback.startsWith("pwm:"))
        assertEquals(1, pwmCalls.size)
        assertEquals(PowerKeyHaptic.EFFECT_LONG_PRESS, pwmCalls.single().first)

        val direct = PowerKeyHaptic.invoke(PwmDirect())
        assertTrue(direct, direct.startsWith("pwm:"))
        assertEquals(2, pwmCalls.size)

        assertTrue(PowerKeyHaptic.invoke(PwmNothing()).startsWith("fail["))
        assertTrue(PowerKeyHaptic.invoke(null).startsWith("fail["))
    }

    @Test
    fun configParsesLegacySwitchValuesAndThetaPowerStandDown() {
        val loaded = ColorOsSuiteConfig.readSnapshot { key ->
            when (key) {
                ColorOsSuiteConfig.KEY_POWER_MODE -> "main"   // legacy 1.0 wake target => enabled
                ColorOsSuiteConfig.KEY_BREENO_MODE -> "off"   // legacy off => disabled
                ColorOsSuiteConfig.KEY_SYSUI_NAV_MODE -> "assist"
                "theta_coloros_a11y_guard" -> "0"            // retired key must be ignored
                else -> null
            }
        }
        assertTrue(loaded.powerEnabled)
        assertFalse(loaded.breenoEnabled)
        assertTrue(loaded.directEnabled)
        assertTrue(loaded.sysuiNavEnabled)
        assertTrue(loaded.virtualDisplayPatchEnabled)
        assertTrue(loaded.aiMemoryEnabled)

        // Stored switch values round-trip.
        val stored = ColorOsSuiteConfig.readSnapshot { key ->
            when (key) {
                ColorOsSuiteConfig.KEY_POWER_MODE -> "0"
                ColorOsSuiteConfig.KEY_BREENO_MODE -> "1"
                ColorOsSuiteConfig.KEY_DIRECT_MODE -> "0"
                ColorOsSuiteConfig.KEY_SYSUI_NAV_MODE -> "1"
                ColorOsSuiteConfig.KEY_SYSUI_HAPTIC -> "0"
                ColorOsSuiteConfig.KEY_VDISPLAY_PATCH -> "0"
                ColorOsSuiteConfig.KEY_AIMEMORY_ENABLED -> "0"
                else -> null
            }
        }
        assertFalse(stored.powerEnabled)
        assertTrue(stored.breenoEnabled)
        assertFalse(stored.directEnabled)
        assertTrue(stored.sysuiNavEnabled)
        assertFalse(stored.sysuiHaptic)
        assertFalse(stored.virtualDisplayPatchEnabled)
        assertFalse(stored.aiMemoryEnabled)

        // Theta Power's own key never feeds this suite's power switch, but triggers stand-down.
        val powerOnly = ColorOsSuiteConfig.readSnapshot { key ->
            if (key == ColorOsSuiteConfig.KEY_THETA_POWER_PLUGIN) "3" else null
        }
        assertTrue(powerOnly.powerEnabled)
        assertTrue(ColorOsSuiteConfig.isThetaPowerPluginActive { key ->
            if (key == ColorOsSuiteConfig.KEY_THETA_POWER_PLUGIN) "3" else null
        })
        assertFalse(ColorOsSuiteConfig.isThetaPowerPluginActive { key ->
            if (key == ColorOsSuiteConfig.KEY_THETA_POWER_PLUGIN) "0" else null
        })
        assertFalse(ColorOsSuiteConfig.isThetaPowerPluginActive { key ->
            if (key == ColorOsSuiteConfig.KEY_THETA_POWER_PLUGIN) "off" else null
        })
        assertFalse(ColorOsSuiteConfig.isThetaPowerPluginActive { null })

        assertEquals("settings --user 0 put secure theta_coloros_power_mode '1'",
            ColorOsSuiteConfig.buildSecurePutCommand(ColorOsSuiteConfig.KEY_POWER_MODE, "1"))
        assertThrows(IllegalArgumentException::class.java) {
            ColorOsSuiteConfig.buildSecurePutCommand("bad;rm -rf /", "1")
        }

        var now = 1_000L
        val debouncer = TriggerDebouncer(minIntervalMs = 500L, clock = { now })
        assertFalse(debouncer.launch { false })
        assertThrows(IllegalStateException::class.java) { debouncer.launch { error("not launched") } }
        assertTrue(debouncer.launch { true })
        now = 1_200L
        assertTrue(debouncer.launch { error("duplicate") })
        now = 1_600L
        assertFalse(debouncer.launch { false })
        assertTrue(debouncer.launch { true })
    }

    @Test
    fun virtualDisplayPolicyStaysScopedToTheta() {
        assertTrue(VirtualDisplayPatchPolicy.isThetaVirtualDisplayName("Theta background"))
        assertFalse(VirtualDisplayPatchPolicy.isThetaVirtualDisplayName("ScreenRecorder"))
        assertFalse(VirtualDisplayPatchPolicy.isThetaVirtualDisplayName("Theta other"))
        assertTrue(VirtualDisplayPatchPolicy.matchesCaller(12000, ColorOsSuiteConfig.THETA_PACKAGE, 12000))
        assertTrue(VirtualDisplayPatchPolicy.matchesCaller(2000, "com.android.shell", null))
        assertFalse(VirtualDisplayPatchPolicy.matchesCaller(12001, ColorOsSuiteConfig.THETA_PACKAGE, 12000))
        assertFalse(VirtualDisplayPatchPolicy.matchesCaller(12001, "com.android.shell", null))
        val upgraded = VirtualDisplayPatchPolicy.computeUpgradedFlags(0)
        assertEquals(0, upgraded and (1 shl 10))
        assertEquals(329, VirtualDisplayPatchPolicy.computeUpgradedFlags(329))
        assertEquals(1353, VirtualDisplayPatchPolicy.computeUpgradedFlags(1353))
        assertTrue(upgraded and (1 shl 3) != 0)  // OWN_CONTENT_ONLY
    }

    @Test
    fun systemUiAssistPolicyMatchesColorOs17MangledEntryPoints() {
        val am = SystemUiAssistantHookPolicy.ASSIST_MANAGER
        assertTrue(SystemUiAssistantHookPolicy.matches(am, "startAssist"))
        assertTrue(SystemUiAssistantHookPolicy.matches(am, "startAssist\$1"))
        assertFalse(SystemUiAssistantHookPolicy.matches(am, "startAssist\$default"))
        assertTrue(SystemUiAssistantHookPolicy.matches(SystemUiAssistantHookPolicy.OCR_BUSINESS, "onLongPressed"))
        assertTrue(SystemUiAssistantHookPolicy.matches(am, "startAssistInternal"))
        assertFalse(SystemUiAssistantHookPolicy.matches(am, "hideAssist"))
        assertFalse(SystemUiAssistantHookPolicy.matches(am, "startAssistLater"))
        val nav = SystemUiAssistantHookPolicy.NAV_BAR_HELPER
        assertTrue(SystemUiAssistantHookPolicy.matches(nav, "startAssistant"))
        assertFalse(SystemUiAssistantHookPolicy.matches(nav, "onDraw"))
        assertFalse(SystemUiAssistantHookPolicy.matches("com.android.systemui.shutdown.AssistManagerEx", "startAssist"))
    }

    @Test
    fun breenoAndColorDirectPoliciesInterceptWakeupsWithoutBreakingSettings() {
        assertTrue(BreenoActivityPolicy.shouldIntercept("com.heytap.speechassist.aichat.WakeupActivity", null))
        assertTrue(BreenoActivityPolicy.shouldIntercept("com.heytap.speechassist.AnyActivity", "android.intent.action.ASSIST"))
        assertFalse(BreenoActivityPolicy.shouldIntercept("com.heytap.speechassist.settings.VoiceSettingsActivity", null))
        assertFalse(BreenoActivityPolicy.shouldIntercept("com.heytap.speechassist.privacy.PrivacyAgreementActivity", null))

        assertFalse(ColorDirectPolicy.isScreenCollectTrigger("com.coloros.colordirectservice.CollectInfoActivity", null))
        assertFalse(ColorDirectPolicy.isScreenCollectTrigger("com.coloros.colordirectservice.DirectSettingsActivity", null))
    }

    @Test
    fun aiMemoryBridgeExtractsNestedJsonAndEnforcesQuerySafety() = runBlocking {
        assertEquals("\"memories\"", ColorOsMemoryQueryEngine.quoteIdentifier("memories"))
        assertThrows(IllegalArgumentException::class.java) {
            ColorOsMemoryQueryEngine.quoteIdentifier("memories; DROP TABLE memories")
        }
        assertEquals("50\\%\\_off", ColorOsMemoryQueryEngine.escapeLike("50%_off"))

        val tmp = Files.createTempFile("sqlite-hdr", ".db").toFile()
        try {
            tmp.writeBytes("SQLite format 3\u0000padding".toByteArray(Charsets.US_ASCII))
            assertTrue(ColorOsMemoryQueryEngine.isPlaintextSqliteFile(tmp))
            tmp.writeBytes("encrypted-cipher-header-bytes".toByteArray(Charsets.US_ASCII))
            assertFalse(ColorOsMemoryQueryEngine.isPlaintextSqliteFile(tmp))
        } finally {
            tmp.delete()
        }

        val sampleStdout = "Result: Bundle[{${ColorOsSuiteConfig.AI_MEMORY_RESULT_KEY}={\"ok\":true,\"count\":1,\"memories\":[{\"memory_id\":\"m1\",\"title\":\"Invoice {2026}\",\"content\":\"Paid \\\"ok\\\"\"}]}}]"
        val extracted = ColorOsMemoryBridgeClient.extractResultJson(sampleStdout)
        assertNotNull(extracted)
        assertTrue(extracted!!.contains("\"memory_id\":\"m1\""))

        val searchClient = ColorOsMemoryBridgeClient { cmd ->
            assertTrue(cmd.contains(ColorOsSuiteConfig.AI_MEMORY_BRIDGE_ENCODED))
            true to sampleStdout
        }
        val searchTool = ColorOsMemorySearchTool(searchClient)
        assertEquals(ToolRisk.READ, searchTool.spec.risk)
        val res = searchTool.call(args("""{"action":"search_memories","query":"Invoice","limit":5}"""), env)
        assertFalse(res.isError)
        assertEquals(ToolEffect.NONE, res.effect)
        assertEquals("1", res.structured!!.jsonObject["count"]!!.jsonPrimitive.content)

        val getClient = ColorOsMemoryBridgeClient {
            true to "Result: Bundle[{${ColorOsSuiteConfig.AI_MEMORY_RESULT_KEY}={\"ok\":true,\"memory\":{\"memory_id\":\"m1\",\"title\":\"Invoice\"}}}]"
        }
        val getTool = ColorOsMemoryGetTool(getClient)
        val getRes = getTool.call(args("""{"memory_id":"m1"}"""), env)
        assertFalse(getRes.isError)
        assertTrue(getRes.text.contains("m1"))

        val brokenClient = ColorOsMemoryBridgeClient { false to "permission denied" }
        val errRes = ColorOsMemorySearchTool(brokenClient).call(args("""{"action":"recent_memories"}"""), env)
        assertTrue(errRes.isError)
    }

    @Test
    fun settingsMetadataSwitchesDynamicallyByLocale() {
        val prev = java.util.Locale.getDefault()
        val page = ColorOsSettingsPage(context = null, memoryClient = null)
        try {
            java.util.Locale.setDefault(java.util.Locale.SIMPLIFIED_CHINESE)
            assertEquals("ColorOS 深度集成套件", page.title)
            assertEquals(
                "电源键、小布、识屏直达、虚拟屏补丁、闪记与个人资料（唤醒目标与无障碍保活沿用 Theta 内置设置）",
                page.summary,
            )

            java.util.Locale.setDefault(java.util.Locale.ENGLISH)
            assertEquals("ColorOS Deep Integration Suite", page.title)
            assertEquals(
                "Power key, Breeno, Direct capture, Virtual Display patch, AI Memory & personal tools (wake destination & keep-alive follow Theta settings)",
                page.summary,
            )
        } finally {
            java.util.Locale.setDefault(prev)
        }
    }
}
