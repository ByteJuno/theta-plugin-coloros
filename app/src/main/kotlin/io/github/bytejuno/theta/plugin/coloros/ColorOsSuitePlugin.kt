package io.github.bytejuno.theta.plugin.coloros

import androidx.compose.runtime.Composable
import io.github.bytejuno.theta.plugin.coloros.personal.*
import io.github.bytejuno.theta.plugin.coloros.memory.ColorOsMemoryBridgeClient
import io.github.bytejuno.theta.plugin.coloros.memory.ColorOsMemoryGetTool
import io.github.bytejuno.theta.plugin.coloros.memory.ColorOsMemorySearchTool
import io.github.bytejuno.theta.plugin.coloros.ui.ColorOsSettingsScreen
import io.github.bytejuno.thetacore.sdk.PluginContext
import io.github.bytejuno.thetacore.sdk.SettingsPage
import io.github.bytejuno.thetacore.sdk.ThetaPlugin

/**
 * Host-side plugin entry for ColorOS Deep Integration Suite.
 * Registers the native multi-level ThetaUi settings page and ColorOS AI Memory Agent tools.
 */
class ColorOsSuitePlugin : ThetaPlugin {
    override suspend fun onEnable(ctx: PluginContext) {
        val memoryClient = ColorOsMemoryBridgeClient.fromContext(ctx)
        ctx.register(ColorOsSettingsPage(ctx, memoryClient))
        ctx.register(ColorOsMemorySearchTool(memoryClient))
        ctx.register(ColorOsMemoryGetTool(memoryClient))
        val access = AccessStore(ctx.prefs)
        val notes = ColorNotes(ctx.appContext)
        ctx.register(NoteTool(access, notes, write = false))
        ctx.register(NoteTool(access, notes, write = true))
        val clock = ClockProvider(ctx.appContext.contentResolver)
        ctx.register(AlarmTool(access, clock, write = false))
        ctx.register(AlarmTool(access, clock, write = true))
        ctx.register(PersonalSearch(access, DeviceIndexReader(ctx)))
    }
}

internal class ColorOsSettingsPage(
    private val context: PluginContext?,
    private val memoryClient: ColorOsMemoryBridgeClient?,
) : SettingsPage {
    override val id: String = "coloros_suite_settings"
    override val title: String get() = ColorOsL10n.settingsTitle(context?.appContext)
    override val summary: String get() = ColorOsL10n.settingsSummary(context?.appContext)
    override val showInHostSettings: Boolean = true

    @Composable
    override fun Content() {
        ColorOsSettingsScreen(context = requireNotNull(context), memoryClient = requireNotNull(memoryClient))
    }
}
