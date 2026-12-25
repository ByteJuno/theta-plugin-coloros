package io.github.bytejuno.theta.plugin.coloros.hook

import io.github.bytejuno.theta.plugin.coloros.ColorOsSuiteConfig
import io.github.bytejuno.thetacore.sdk.HookEnvironment
import io.github.bytejuno.thetacore.sdk.HookPlugin

/**
 * Multi-target Hook entry point for the unified ColorOS Deep Integration Suite.
 * Dispatches strictly by [HookEnvironment.target] and isolates each sub-module so ROM differences
 * in one hook never break sibling hooks inside the same target process.
 */
class ColorOsSuiteHook : HookPlugin {
    override fun install(environment: HookEnvironment) {
        val target = environment.target
        environment.logDiagnostic("ColorOsSuite v${ColorOsSuiteConfig.PLUGIN_VERSION} initializing target=$target")
        var totalInstalled = 0

        when (target) {
            ColorOsSuiteConfig.TARGET_SYSTEM, "system_server", "android" -> {
                totalInstalled += PowerKeyWakeupHook.install(environment)
                totalInstalled += VirtualDisplayPatchHook.install(environment)
                totalInstalled += AccessibilityGuardHook.install(environment)
            }
            ColorOsSuiteConfig.TARGET_SYSTEMUI -> {
                totalInstalled += SystemUiNavAssistHook.install(environment)
            }
            ColorOsSuiteConfig.TARGET_BREENO -> {
                totalInstalled += BreenoWakeupHook.install(environment)
            }
            ColorOsSuiteConfig.TARGET_COLOR_DIRECT -> {
                totalInstalled += ColorDirectHook.install(environment)
            }
            ColorOsSuiteConfig.TARGET_AI_MEMORY -> {
                totalInstalled += ColorOsAiMemoryHook.install(environment)
            }
            else -> {
                environment.logDiagnostic("ColorOsSuite skipped unrecognized target=$target")
            }
        }

        environment.logDiagnostic("ColorOsSuite [$target] active hooks=$totalInstalled")
    }
}
