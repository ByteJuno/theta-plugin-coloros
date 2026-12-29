package io.github.bytejuno.theta.plugin.coloros

import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import io.github.bytejuno.thetacore.sdk.HookEnvironment
import java.util.Locale

/**
 * Shared constants, Settings.Secure keys, and pure policy models for the ColorOS Deep Integration Suite.
 *
 * Every hooked process reads live settings via [Settings.Secure] without requiring a reboot for switch changes.
 * Wake destination ("quick ask" vs "full chat") and auto-voice are owned by Theta's built-in
 * 「设置 → 语音与朗读 → 助手唤醒」 page, so this plugin only stores per-trigger on/off switches.
 */
object ColorOsSuiteConfig {
    const val PLUGIN_ID = "io.github.bytejuno.theta.plugin.coloros"
    const val PLUGIN_VERSION = "1.5.0"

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

    // Keys kept from 1.0 so existing installs upgrade in place. Values are now "1"/"0" switches;
    // legacy 1.0 values ("assist"/"main"/"off") are still parsed for backward compatibility.
    const val KEY_POWER_MODE = "theta_coloros_power_mode"
    const val KEY_BREENO_MODE = "theta_coloros_breeno_mode"
    const val KEY_DIRECT_MODE = "theta_coloros_direct_mode"
    const val KEY_SYSUI_NAV_MODE = "theta_coloros_sysui_nav_mode"
    const val KEY_CIRCLE_SEARCH = "theta_coloros_circle_search"
    const val KEY_SYSUI_HAPTIC = "theta_coloros_sysui_haptic"
    const val KEY_VDISPLAY_PATCH = "theta_coloros_vdisplay_patch"
    const val KEY_AIMEMORY_ENABLED = "theta_coloros_aimemory_enabled"

    // Read-only key owned by the dedicated Theta Power plugin. When it holds an active mode this
    // suite stands down for the power key so the two plugins never wake Theta twice.
    const val KEY_THETA_POWER_PLUGIN = "theta_power_v2_mode"

    // ContentProvider bridge constants for ColorOS AI Memory (闪记 / 小布记忆).
    const val AI_MEMORY_PROVIDER_AUTHORITY = "com.oplus.aimemory.provider.DataShareProvider"
    const val AI_MEMORY_PROVIDER_URI = "content://$AI_MEMORY_PROVIDER_AUTHORITY"
    const val AI_MEMORY_BRIDGE_METHOD = "io.github.bytejuno.theta.coloros.memory.v1"
    const val AI_MEMORY_BRIDGE_ENCODED = "io.github.bytejuno.theta.coloros.memory.v2"
    const val AI_MEMORY_RESULT_KEY = "theta_coloros_memory_json"
    const val AI_MEMORY_ARG_OP = "op"
    const val AI_MEMORY_ARG_PAYLOAD = "payload"

    /**
     * Parses a boolean switch, accepting both 1.0 wake modes ("assist"/"main"/"off") and 0/1 flags.
     */
    fun parseEnabled(raw: String?, default: Boolean): Boolean {
        val normalized = raw?.trim()?.lowercase(Locale.ROOT) ?: return default
        return when (normalized) {
            "1", "true", "on", "yes", "assist", "quick", "voice", "app", "chat", "main" -> true
            "0", "false", "off", "no", "none", "disabled" -> false
            else -> default
        }
    }

    fun parseFlag(raw: String?, default: Boolean): Boolean = parseEnabled(raw, default)

    /**
     * True when Theta Power (dedicated power-key plugin) has an active mode stored.
     * Its value is an integer mode (1..4, optionally +8 for vibration); 0/absent means off.
     */
    fun isThetaPowerPluginActive(getSetting: (String) -> String?): Boolean {
        val raw = getSetting(KEY_THETA_POWER_PLUGIN)?.trim() ?: return false
        if (raw.isEmpty()) return false
        val parsed = raw.toIntOrNull()
        return if (parsed != null) parsed != 0 else parseEnabled(raw, default = false)
    }

    fun isThetaPowerPluginActive(resolver: ContentResolver?): Boolean {
        if (resolver == null) return false
        return isThetaPowerPluginActive { key -> readSetting(resolver, key) }
    }

    fun readSnapshot(getSetting: (String) -> String?): ColorOsSuiteSettings = ColorOsSuiteSettings(
        powerEnabled = parseEnabled(getSetting(KEY_POWER_MODE), true),
        breenoEnabled = parseEnabled(getSetting(KEY_BREENO_MODE), true),
        directEnabled = parseEnabled(getSetting(KEY_DIRECT_MODE), true),
        circleSearch = getSetting(KEY_CIRCLE_SEARCH) == "1",
        sysuiNavEnabled = parseEnabled(getSetting(KEY_SYSUI_NAV_MODE), false),
        sysuiHaptic = parseEnabled(getSetting(KEY_SYSUI_HAPTIC), true),
        virtualDisplayPatchEnabled = parseEnabled(getSetting(KEY_VDISPLAY_PATCH), true),
        aiMemoryEnabled = parseEnabled(getSetting(KEY_AIMEMORY_ENABLED), true),
    )

    fun readFromResolver(resolver: ContentResolver?): ColorOsSuiteSettings {
        if (resolver == null) return ColorOsSuiteSettings()
        return readSnapshot { key ->
            readSetting(resolver, key)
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

    /**
     * Wakes Theta through the host's ACTION_ASSIST contract. Theta itself applies the built-in
     * 「助手唤醒」 destination and auto-voice preferences, so the plugin never picks MainActivity
     * or QuickAsk directly.
     */
    fun launchWakeup(
        env: HookEnvironment,
        context: Context,
        initialText: String? = null,
        autoSend: Boolean = false,
    ): Boolean {
        if (runCatching { env.launchThetaWakeup(context, initialText, autoSend) }.getOrDefault(false)) return true
        return startExplicitActivity(context, THETA_ASSIST_ACTIVITY, Intent.ACTION_ASSIST, initialText, autoSend)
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

data class ColorOsSuiteSettings(
    val powerEnabled: Boolean = true,
    val breenoEnabled: Boolean = true,
    val directEnabled: Boolean = true,
    val sysuiNavEnabled: Boolean = false,
    val circleSearch: Boolean = false,
    val sysuiHaptic: Boolean = true,
    val virtualDisplayPatchEnabled: Boolean = true,
    val aiMemoryEnabled: Boolean = true,
)

/** Thread-safe trigger debouncer preventing duplicate system signals from double-launching Theta. */
class TriggerDebouncer(
    private val minIntervalMs: Long = 750L,
    private val clock: () -> Long = android.os.SystemClock::elapsedRealtime,
) {
    private var lastSuccess: Long? = null
    private var launching = false

    /** Do not hold the monitor over a Binder call. Only successful launches start the cooldown. */
    fun launch(start: () -> Boolean): Boolean {
        synchronized(this) {
            if (launching || lastSuccess?.let { clock() - it in 0L until minIntervalMs } == true) return true
            launching = true
        }
        var success = false
        try {
            success = start()
            return success
        } finally {
            synchronized(this) {
                launching = false
                if (success) lastSuccess = clock()
            }
        }
    }
}
