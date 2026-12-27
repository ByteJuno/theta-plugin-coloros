package io.github.bytejuno.theta.plugin.coloros.hook

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import io.github.bytejuno.theta.plugin.coloros.ColorOsSuiteConfig
import io.github.bytejuno.theta.plugin.coloros.TriggerDebouncer
import io.github.bytejuno.thetacore.sdk.HookCall
import io.github.bytejuno.thetacore.sdk.HookEnvironment
import java.util.Locale

/** Pure classification rules for Breeno wakeup activities so Settings/About screens stay usable. */
internal object BreenoActivityPolicy {
    private val ignoredKeywords = listOf(
        "setting", "preference", "about", "permission", "privacy", "agreement",
        "license", "feedback", "update", "training", "enroll", "wakeword",
    )

    private val wakeupKeywords = listOf(
        "assist", "speech", "voice", "wakeup", "breeno", "dialog", "aichat", "chat", "home", "main",
    )

    fun shouldIntercept(activityClassName: String, intentAction: String?): Boolean {
        val lowerClass = activityClassName.lowercase(Locale.ROOT)
        if (ignoredKeywords.any { it in lowerClass }) return false
        if (intentAction == Intent.ACTION_ASSIST || intentAction == Intent.ACTION_VOICE_COMMAND) return true
        return wakeupKeywords.any { it in lowerClass }
    }

    fun extractQuery(intent: Intent?): String? {
        if (intent == null) return null
        val candidateKeys = listOf(
            Intent.EXTRA_TEXT,
            "query",
            "speech_text",
            "voice_text",
            "asr_text",
            "input_text",
            "text",
        )
        for (key in candidateKeys) {
            val value = runCatching { intent.getStringExtra(key) }.getOrNull()?.trim()
            if (!value.isNullOrEmpty() && value.length <= 2000) return value
        }
        return null
    }
}

/**
 * Intercepts ColorOS Breeno (`com.heytap.speechassist`) voice/headset/assist wakeup launches
 * and hands off cleanly to Theta (preserving optional captured voice query text).
 */
internal object BreenoWakeupHook {
    private val debouncer = TriggerDebouncer(minIntervalMs = 700L)

    fun install(env: HookEnvironment): Int {
        var count = 0

        count += HookReflect.beforeOverloadsOrSingle(
            env = env,
            className = "android.app.Activity",
            methodName = "onCreate",
            fallbackParams = listOf("android.os.Bundle"),
        ) { call ->
            val activity = call.thisObject as? Activity ?: return@beforeOverloadsOrSingle
            maybeIntercept(env, activity, activity.intent, "onCreate")
        }

        count += HookReflect.beforeOverloadsOrSingle(
            env = env,
            className = "android.app.Activity",
            methodName = "onNewIntent",
            fallbackParams = listOf("android.content.Intent"),
        ) { call ->
            val activity = call.thisObject as? Activity ?: return@beforeOverloadsOrSingle
            val intent = (call.args.firstOrNull() as? Intent) ?: activity.intent
            maybeIntercept(env, activity, intent, "onNewIntent")
        }

        env.logDiagnostic("BreenoWakeupHook installed=$count")
        return count
    }

    private fun maybeIntercept(env: HookEnvironment, activity: Activity, intent: Intent?, stage: String) {
        if (activity.packageName != ColorOsSuiteConfig.TARGET_BREENO) return
        val cls = activity.javaClass.name
        if (!BreenoActivityPolicy.shouldIntercept(cls, intent?.action)) return
        val cfg = ColorOsSuiteConfig.readFromResolver(activity.contentResolver)
        if (!cfg.breenoEnabled) return
        if (!debouncer.tryAcquire()) {
            runCatching { activity.finish() }
            return
        }
        val query = BreenoActivityPolicy.extractQuery(intent)
        val launched = ColorOsSuiteConfig.launchWakeup(
            env = env,
            context = activity,
            initialText = query,
            autoSend = !query.isNullOrBlank(),
        )
        if (launched) {
            env.logDiagnostic("Breeno[$stage] intercepted ${cls.substringAfterLast('.')} -> Theta")
            runCatching { activity.finish() }
        }
    }
}

/** Pure intent classification for ColorOS Direct / 识屏 (`com.coloros.colordirectservice`). */
internal object ColorDirectPolicy {
    fun isScreenCollectTrigger(className: String, intent: Intent?): Boolean {
        val lower = className.lowercase(Locale.ROOT)
        if ("setting" in lower || "preference" in lower) return false
        if ("collect" in lower || "direct" in lower || "ocr" in lower || "screen" in lower) return true
        val action = intent?.action?.lowercase(Locale.ROOT).orEmpty()
        return "direct" in action || "collect" in action || "finger" in action
    }

    fun extractDirectText(intent: Intent?): String? {
        if (intent == null) return null
        val keys = listOf(Intent.EXTRA_TEXT, "direct_text", "ocr_text", "text", "query")
        for (key in keys) {
            val text = runCatching { intent.getStringExtra(key) }.getOrNull()?.trim()
            if (!text.isNullOrEmpty() && text.length <= 4000) return text
        }
        return null
    }
}

/**
 * Intercepts ColorOS Direct / 识屏直达 (`com.coloros.colordirectservice`) trigger activities
 * (e.g. double-finger press / smart screen direct) and routes them into Theta instead of OEM overlay.
 */
internal object ColorDirectHook {
    private val debouncer = TriggerDebouncer(minIntervalMs = 700L)

    fun install(env: HookEnvironment): Int {
        var count = 0

        count += HookReflect.beforeOverloadsOrSingle(
            env = env,
            className = "android.app.Activity",
            methodName = "onCreate",
            fallbackParams = listOf("android.os.Bundle"),
        ) { call ->
            val activity = call.thisObject as? Activity ?: return@beforeOverloadsOrSingle
            maybeIntercept(env, activity, activity.intent, "onCreate")
        }

        count += HookReflect.beforeOverloadsOrSingle(
            env = env,
            className = "android.app.Activity",
            methodName = "onNewIntent",
            fallbackParams = listOf("android.content.Intent"),
        ) { call ->
            val activity = call.thisObject as? Activity ?: return@beforeOverloadsOrSingle
            val intent = (call.args.firstOrNull() as? Intent) ?: activity.intent
            maybeIntercept(env, activity, intent, "onNewIntent")
        }

        env.logDiagnostic("ColorDirectHook installed=$count")
        return count
    }

    private fun maybeIntercept(env: HookEnvironment, activity: Activity, intent: Intent?, stage: String) {
        if (activity.packageName != ColorOsSuiteConfig.TARGET_COLOR_DIRECT) return
        val cls = activity.javaClass.name
        if (!ColorDirectPolicy.isScreenCollectTrigger(cls, intent)) return
        if (!ColorOsSuiteConfig.readFromResolver(activity.contentResolver).directEnabled) return
        if (!debouncer.tryAcquire()) {
            runCatching { activity.finish() }
            return
        }
        val text = ColorDirectPolicy.extractDirectText(intent)
        val launched = ColorOsSuiteConfig.launchWakeup(env, activity, initialText = text, autoSend = false)
        if (launched) {
            env.logDiagnostic("ColorDirect[$stage] intercepted ${cls.substringAfterLast('.')} -> Theta")
            runCatching { activity.finish() }
        }
    }
}

/**
 * Selects the SystemUI assist entry points that cover bottom-bar / corner assistant gestures.
 *
 * ColorOS 17 compiles AssistManager's Kotlin entry as `startAssist$1(Bundle)` and funnels the
 * gesture through `startAssistInternal(Context, Bundle, ComponentName, boolean)`, so matching the
 * AOSP name `startAssist` alone resolved zero methods and left the SystemUI slot in ERROR.
 */
internal object SystemUiAssistantHookPolicy {
    const val ASSIST_MANAGER = "com.android.systemui.assist.AssistManager"
    const val NAV_BAR_HELPER = "com.android.systemui.navigationbar.NavBarHelper"

    fun matches(className: String, methodName: String): Boolean = when (className) {
        ASSIST_MANAGER -> methodName == "startAssist" ||
            methodName == "startAssistInternal" ||
            methodName.startsWith("startAssist$")
        NAV_BAR_HELPER -> methodName == "startAssistant"
        else -> false
    }
}

/**
 * Intercepts ColorOS SystemUI bottom-bar / corner assistant gestures (`AssistManager` entry points
 * and `NavBarHelper.startAssistant`) and wakes Theta with optional native ColorOS `VibrationHelper`
 * haptic feedback. Strictly wakes Theta — never Google/Gemini.
 */
internal object SystemUiNavAssistHook {
    private const val OPLUS_VIBRATION_HELPER = "com.oplus.systemui.navigationbar.gesture.VibrationHelper"
    private val debouncer = TriggerDebouncer(minIntervalMs = 700L)

    private val hookClasses = listOf(
        SystemUiAssistantHookPolicy.ASSIST_MANAGER,
        SystemUiAssistantHookPolicy.NAV_BAR_HELPER,
    )

    fun install(env: HookEnvironment): Int {
        var count = 0
        for (className in hookClasses) {
            val clazz = loadTargetClass(env, className)
            if (clazz == null) {
                env.logDiagnostic("SystemUiNavAssistHook class missing: $className")
                continue
            }
            val methods = runCatching { clazz.declaredMethods.toList() }.getOrDefault(emptyList())
                .filter { SystemUiAssistantHookPolicy.matches(className, it.name) }
            if (methods.isEmpty()) {
                val declared = runCatching {
                    clazz.declaredMethods.joinToString(",") { it.name }
                }.getOrDefault("")
                env.logDiagnostic("SystemUiNavAssistHook no match on $className; declared=[${declared.take(300)}]")
                continue
            }
            env.logDiagnostic(
                "SystemUiNavAssistHook $className methods=" + methods.joinToString(",") { it.name },
            )
            for (method in methods) {
                val hooked = runCatching {
                    env.beforeDeclaredMethod(method) { call -> onAssistEntry(env, call) }
                    true
                }.getOrElse {
                    env.logDiagnostic(
                        "SystemUiNavAssistHook hook failed ${clazz.simpleName}.${method.name}: " +
                            "${it.javaClass.simpleName}: ${it.message}",
                    )
                    false
                }
                if (hooked) count += 1
            }
        }
        if (count == 0) {
            // Legacy fallback for ROM builds that still declare the plain AOSP `startAssist`.
            count += HookReflect.beforeOverloadsOrSingle(
                env = env,
                className = SystemUiAssistantHookPolicy.ASSIST_MANAGER,
                methodName = "startAssist",
                fallbackParams = listOf("android.os.Bundle"),
            ) { call -> onAssistEntry(env, call) }
        }
        env.logDiagnostic("SystemUiNavAssistHook installed=$count")
        return count
    }

    private fun loadTargetClass(env: HookEnvironment, className: String): Class<*>? {
        env.classLoader?.let { loader ->
            runCatching { Class.forName(className, false, loader) }.getOrNull()?.let { return it }
        }
        (env.appContext as? Context)?.classLoader?.let { loader ->
            runCatching { Class.forName(className, false, loader) }.getOrNull()?.let { return it }
        }
        return runCatching { Class.forName(className) }.getOrNull()
    }

    private fun onAssistEntry(env: HookEnvironment, call: HookCall) {
        val args = call.args
        val context = (args.firstOrNull { it is Context } as? Context)
            ?: (HookReflect.findFieldValue(call.thisObject, "mContext") as? Context)
            ?: (env.appContext as? Context)
            ?: return
        val cfg = ColorOsSuiteConfig.readFromResolver(context.contentResolver)
        if (!cfg.sysuiNavEnabled) return
        if (!debouncer.tryAcquire()) {
            call.returnEarly(null)
            return
        }
        val bundle = args.firstOrNull { it is Bundle } as? Bundle
        val initialText = bundle?.getString(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
        val launched = ColorOsSuiteConfig.launchWakeup(env, context, initialText = initialText)
        if (launched) {
            val haptic = WakeupHaptic.request(context, cfg.sysuiHaptic) {
                triggerOplusNavVibration(context, env.classLoader)
            }
            env.logDiagnostic("SystemUI[assist] launched Theta haptic=$haptic")
            call.returnEarly(null)
        }
    }

    private fun triggerOplusNavVibration(context: Context, loader: ClassLoader?): Boolean {
        val clazz = Class.forName(OPLUS_VIBRATION_HELPER, false, loader ?: context.classLoader)
        val instance = clazz.getMethod("getInstance", Context::class.java).invoke(null, context) ?: return false
        val vibrate = clazz.methods.firstOrNull {
            it.name == "vibrateCustomized" && (it.parameterTypes.contentEquals(arrayOf(Integer.TYPE)) ||
                it.parameterTypes.contentEquals(arrayOf(Integer.TYPE, java.lang.Boolean.TYPE)))
        } ?: return false
        val result = if (vibrate.parameterCount == 1) vibrate.invoke(instance, 0)
            else vibrate.invoke(instance, 0, true)
        return result != false
    }
}
