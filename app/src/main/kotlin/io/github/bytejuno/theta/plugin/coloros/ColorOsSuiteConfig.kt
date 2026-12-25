package io.github.bytejuno.theta.plugin.coloros

import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import io.github.bytejuno.thetacore.sdk.HookEnvironment
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Shared constants, Settings.Secure keys, and pure policy models for the ColorOS Deep Integration Suite.
 * Every hooked process reads live settings via [Settings.Secure] without requiring a reboot for mode changes.
 */
object ColorOsSuiteConfig {
    const val PLUGIN_ID = "io.github.bytejuno.theta.plugin.coloros"
    const val PLUGIN_VERSION = "1.0.0"

    const val THETA_PACKAGE = "io.github.bytejuno.thetacore"
    const val THETA_MAIN_ACTIVITY = "io.github.bytejuno.thetacore.MainActivity"
    const val THETA_ASSIST_ACTIVITY = "io.github.bytejuno.thetacore.entry.AssistActivity"
    const val THETA_A11Y_COMPONENT = "$THETA_PACKAGE/$THETA_PACKAGE.screen.ThetaAccessibilityService"

    const val TARGET_SYSTEM = "system"
    const val TARGET_SYSTEMUI = "com.android.systemui"
    const val TARGET_BREENO = "com.heytap.speechassist"
    const val TARGET_COLOR_DIRECT = "com.coloros.colordirectservice"
    const val TARGET_AI_MEMORY = "com.oplus.aimemory"

    val ALL_TARGETS: List<String> = listOf(
        TARGET_SYSTEM,
        TARGET_SYSTEMUI,
        TARGET_BREENO,
        TARGET_COLOR_DIRECT,
        TARGET_AI_MEMORY,
    )

    // Settings.Secure keys shared between Theta host settings UI (written via Root) and hooked processes.
    const val KEY_POWER_MODE = "theta_coloros_power_mode"
    const val KEY_BREENO_MODE = "theta_coloros_breeno_mode"
    const val KEY_DIRECT_MODE = "theta_coloros_direct_mode"
    const val KEY_SYSUI_NAV_MODE = "theta_coloros_sysui_nav_mode"
    const val KEY_SYSUI_HAPTIC = "theta_coloros_sysui_haptic"
    const val KEY_A11Y_GUARD = "theta_coloros_a11y_guard"
    const val KEY_A11Y_USER_DISABLED = "theta_coloros_a11y_user_disabled"
    const val KEY_VDISPLAY_PATCH = "theta_coloros_vdisplay_patch"
    const val KEY_AIMEMORY_ENABLED = "theta_coloros_aimemory_enabled"

    // Legacy key from retired io.github.bytejuno.theta.plugin.coloroswakeup for seamless fallback/migration.
    const val LEGACY_POWER_MODE = "theta_power_v2_mode"

    // ContentProvider bridge constants for ColorOS AI Memory (闪记 / 小布记忆).
    const val AI_MEMORY_PROVIDER_AUTHORITY = "com.oplus.aimemory.provider.DataShareProvider"
    const val AI_MEMORY_PROVIDER_URI = "content://$AI_MEMORY_PROVIDER_AUTHORITY"
    const val AI_MEMORY_BRIDGE_METHOD = "io.github.bytejuno.theta.coloros.memory.v1"
    const val AI_MEMORY_RESULT_KEY = "theta_coloros_memory_json"
    const val AI_MEMORY_ARG_OP = "op"
    const val AI_MEMORY_ARG_PAYLOAD = "payload"

    fun parseWakeupMode(raw: String?, default: WakeupMode): WakeupMode {
        val normalized = raw?.trim()?.lowercase(Locale.ROOT) ?: return default
        return when (normalized) {
            "assist", "quick", "voice", "1", "true" -> WakeupMode.ASSIST
            "main", "app", "chat" -> WakeupMode.MAIN
            "off", "disabled", "none", "0", "false" -> WakeupMode.OFF
            else -> default
        }
    }

    fun parseFlag(raw: String?, default: Boolean): Boolean {
        val normalized = raw?.trim()?.lowercase(Locale.ROOT) ?: return default
        return when (normalized) {
            "1", "true", "on", "yes" -> true
            "0", "false", "off", "no" -> false
            else -> default
        }
    }

    fun readSnapshot(getSetting: (String) -> String?): ColorOsSuiteSettings {
        val rawPower = getSetting(KEY_POWER_MODE)?.takeIf { it.isNotBlank() }
            ?: getSetting(LEGACY_POWER_MODE)?.takeIf { it.isNotBlank() }
        return ColorOsSuiteSettings(
            powerMode = parseWakeupMode(rawPower, WakeupMode.ASSIST),
            breenoMode = parseWakeupMode(getSetting(KEY_BREENO_MODE), WakeupMode.ASSIST),
            directMode = parseWakeupMode(getSetting(KEY_DIRECT_MODE), WakeupMode.ASSIST),
            sysuiNavMode = parseWakeupMode(getSetting(KEY_SYSUI_NAV_MODE), WakeupMode.OFF),
            sysuiHaptic = parseFlag(getSetting(KEY_SYSUI_HAPTIC), true),
            a11yGuardEnabled = parseFlag(getSetting(KEY_A11Y_GUARD), true),
            virtualDisplayPatchEnabled = parseFlag(getSetting(KEY_VDISPLAY_PATCH), true),
            aiMemoryEnabled = parseFlag(getSetting(KEY_AIMEMORY_ENABLED), true),
        )
    }

    fun readFromResolver(resolver: ContentResolver?): ColorOsSuiteSettings {
        if (resolver == null) return ColorOsSuiteSettings()
        return readSnapshot { key ->
            runCatching { Settings.Secure.getString(resolver, key) }.getOrNull()
        }
    }

    fun readSetting(resolver: ContentResolver?, key: String): String? {
        if (resolver == null) return null
        return runCatching { Settings.Secure.getString(resolver, key) }.getOrNull()
    }

    fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    fun buildSecurePutCommand(key: String, value: String): String {
        require(Regex("^[a-z0-9_]+$").matches(key)) { "Invalid settings key: $key" }
        return "settings --user 0 put secure $key ${shellQuote(value)}"
    }

    fun buildSecureGetCommand(key: String): String {
        require(Regex("^[a-z0-9_]+$").matches(key)) { "Invalid settings key: $key" }
        return "settings --user 0 get secure $key"
    }

    fun launchTheta(
        env: HookEnvironment,
        context: Context,
        mode: WakeupMode,
        initialText: String? = null,
        autoSend: Boolean = false,
    ): Boolean = when (mode) {
        WakeupMode.OFF -> false
        WakeupMode.ASSIST -> {
            if (env.launchThetaWakeup(context, initialText, autoSend)) {
                true
            } else {
                startExplicitActivity(context, THETA_ASSIST_ACTIVITY, Intent.ACTION_ASSIST, initialText, autoSend)
            }
        }
        WakeupMode.MAIN -> startExplicitActivity(context, THETA_MAIN_ACTIVITY, Intent.ACTION_MAIN, initialText, autoSend)
    }

    private fun startExplicitActivity(
        context: Context,
        activityClass: String,
        action: String,
        initialText: String?,
        autoSend: Boolean,
    ): Boolean = runCatching {
        val intent = Intent(action).apply {
            component = ComponentName(THETA_PACKAGE, activityClass)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (!initialText.isNullOrBlank()) {
                putExtra("io.github.bytejuno.thetacore.extra.INITIAL_TEXT", initialText)
                putExtra(Intent.EXTRA_TEXT, initialText)
            }
            if (autoSend) {
                putExtra("io.github.bytejuno.thetacore.extra.AUTO_SEND", true)
            }
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}

enum class WakeupMode(val wireValue: String) {
    ASSIST("assist"),
    MAIN("main"),
    OFF("off"),
}

data class ColorOsSuiteSettings(
    val powerMode: WakeupMode = WakeupMode.ASSIST,
    val breenoMode: WakeupMode = WakeupMode.ASSIST,
    val directMode: WakeupMode = WakeupMode.ASSIST,
    val sysuiNavMode: WakeupMode = WakeupMode.OFF,
    val sysuiHaptic: Boolean = true,
    val a11yGuardEnabled: Boolean = true,
    val virtualDisplayPatchEnabled: Boolean = true,
    val aiMemoryEnabled: Boolean = true,
)

/** Thread-safe trigger debouncer preventing duplicate system signals from double-launching Theta. */
class TriggerDebouncer(
    private val minIntervalMs: Long = 750L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lastTriggerMs = AtomicLong(0L)

    fun tryAcquire(): Boolean {
        val now = clock()
        while (true) {
            val prev = lastTriggerMs.get()
            if (prev != 0L && now - prev < minIntervalMs) return false
            if (lastTriggerMs.compareAndSet(prev, now)) return true
        }
    }
}
