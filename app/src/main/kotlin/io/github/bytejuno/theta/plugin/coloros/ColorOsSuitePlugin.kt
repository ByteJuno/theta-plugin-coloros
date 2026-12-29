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

private class ColorOsSettingsPage(
    private val context: PluginContext,
    private val memoryClient: ColorOsMemoryBridgeClient,
) : SettingsPage {
    override val id: String = "coloros_suite_settings"
    override val title: String = "ColorOS 深度集成套件"
    override val summary: String = "电源键、小布、识屏直达、虚拟屏补丁、闪记与个人资料（唤醒目标与无障碍保活沿用 Theta 内置设置）"
    override val showInHostSettings: Boolean = true

    @Composable
    override fun Content() {
        ColorOsSettingsScreen(context = context, memoryClient = memoryClient)
    }
}
