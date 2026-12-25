package io.github.bytejuno.theta.plugin.coloros

import io.github.bytejuno.theta.plugin.coloros.hook.AccessibilityGuardPolicy
import io.github.bytejuno.theta.plugin.coloros.hook.BreenoActivityPolicy
import io.github.bytejuno.theta.plugin.coloros.hook.ColorDirectPolicy
import io.github.bytejuno.theta.plugin.coloros.hook.VirtualDisplayPatchPolicy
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
    fun configParsesModesFlagsLegacyFallbackAndShellQuoting() {
        val migrated = ColorOsSuiteConfig.readSnapshot { key ->
            when (key) {
                ColorOsSuiteConfig.LEGACY_POWER_MODE -> "main"
                ColorOsSuiteConfig.KEY_BREENO_MODE -> "off"
                ColorOsSuiteConfig.KEY_SYSUI_NAV_MODE -> "assist"
                ColorOsSuiteConfig.KEY_A11Y_GUARD -> "0"
                else -> null
            }
        }
        assertEquals(WakeupMode.MAIN, migrated.powerMode)
        assertEquals(WakeupMode.OFF, migrated.breenoMode)
        assertEquals(WakeupMode.ASSIST, migrated.directMode)
        assertEquals(WakeupMode.ASSIST, migrated.sysuiNavMode)
        assertFalse(migrated.a11yGuardEnabled)
        assertTrue(migrated.virtualDisplayPatchEnabled)
        assertTrue(migrated.aiMemoryEnabled)

        assertEquals("settings --user 0 put secure theta_coloros_power_mode 'assist'",
            ColorOsSuiteConfig.buildSecurePutCommand(ColorOsSuiteConfig.KEY_POWER_MODE, "assist"))
        assertThrows(IllegalArgumentException::class.java) {
            ColorOsSuiteConfig.buildSecurePutCommand("bad;rm -rf /", "1")
        }

        var now = 1_000L
        val debouncer = TriggerDebouncer(minIntervalMs = 500L, clock = { now })
        assertTrue(debouncer.tryAcquire())
        now = 1_200L
        assertFalse(debouncer.tryAcquire())
        now = 1_600L
        assertTrue(debouncer.tryAcquire())
    }

    @Test
    fun accessibilityAndVirtualDisplayPoliciesStayScopedToTheta() {
        assertFalse(AccessibilityGuardPolicy.containsThetaService(null))
        assertFalse(AccessibilityGuardPolicy.containsThetaService("com.other/.Service"))
        val restored = AccessibilityGuardPolicy.ensureThetaServicePresent("com.other/.Service")
        assertTrue(AccessibilityGuardPolicy.containsThetaService(restored))
        assertTrue(restored.startsWith("com.other/.Service:"))
        // Idempotent when already present.
        assertEquals(restored, AccessibilityGuardPolicy.ensureThetaServicePresent(restored))

        assertTrue(VirtualDisplayPatchPolicy.isThetaVirtualDisplayName("Theta background"))
        assertFalse(VirtualDisplayPatchPolicy.isThetaVirtualDisplayName("ScreenRecorder"))
        assertTrue(VirtualDisplayPatchPolicy.isAuthorizedCallerPackage(ColorOsSuiteConfig.THETA_PACKAGE))
        assertTrue(VirtualDisplayPatchPolicy.isAuthorizedCallerPackage("com.android.shell"))
        assertFalse(VirtualDisplayPatchPolicy.isAuthorizedCallerPackage("com.evil.app"))
        val upgraded = VirtualDisplayPatchPolicy.computeUpgradedFlags(0)
        assertTrue(upgraded and (1 shl 10) != 0) // TRUSTED
        assertTrue(upgraded and (1 shl 3) != 0)  // OWN_CONTENT_ONLY
    }

    @Test
    fun breenoAndColorDirectPoliciesInterceptWakeupsWithoutBreakingSettings() {
        assertTrue(BreenoActivityPolicy.shouldIntercept("com.heytap.speechassist.aichat.WakeupActivity", null))
        assertTrue(BreenoActivityPolicy.shouldIntercept("com.heytap.speechassist.AnyActivity", "android.intent.action.ASSIST"))
        assertFalse(BreenoActivityPolicy.shouldIntercept("com.heytap.speechassist.settings.VoiceSettingsActivity", null))
        assertFalse(BreenoActivityPolicy.shouldIntercept("com.heytap.speechassist.privacy.PrivacyAgreementActivity", null))

        assertTrue(ColorDirectPolicy.isScreenCollectTrigger("com.coloros.colordirectservice.CollectInfoActivity", null))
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
            assertTrue(cmd.contains(ColorOsSuiteConfig.AI_MEMORY_BRIDGE_METHOD))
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
}
