package io.github.bytejuno.theta.plugin.coloros

import androidx.compose.runtime.Composable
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
    override fun onLoad(context: PluginContext) {
        val memoryClient = ColorOsMemoryBridgeClient.fromContext(context)
        context.register(ColorOsSettingsPage(context, memoryClient))
        context.register(ColorOsMemorySearchTool(memoryClient))
        context.register(ColorOsMemoryGetTool(memoryClient))
    }
}

private class ColorOsSettingsPage(
    private val context: PluginContext,
    private val memoryClient: ColorOsMemoryBridgeClient,
) : SettingsPage {
    override val id: String = "coloros_suite_settings"
    override val title: String = "ColorOS 深度集成套件"
    override val summary: String = "电源键、小布、识屏直达、系统守护、虚拟屏与闪记记忆库"
    override val showInHostSettings: Boolean = true

    @Composable
    override fun Content() {
        ColorOsSettingsScreen(context = context, memoryClient = memoryClient)
    }
}
