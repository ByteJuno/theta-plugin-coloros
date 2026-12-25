package io.github.bytejuno.theta.plugin.coloros.hook

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import io.github.bytejuno.theta.plugin.coloros.ColorOsSuiteConfig
import io.github.bytejuno.theta.plugin.coloros.TriggerDebouncer
import io.github.bytejuno.theta.plugin.coloros.WakeupMode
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
        val mode = ColorOsSuiteConfig.readFromResolver(activity.contentResolver).breenoMode
        if (mode == WakeupMode.OFF) return
        if (!debouncer.tryAcquire()) {
            runCatching { activity.finish() }
            return
        }
        val query = BreenoActivityPolicy.extractQuery(intent)
        val launched = ColorOsSuiteConfig.launchTheta(
            env = env,
            context = activity,
            mode = mode,
            initialText = query,
            autoSend = !query.isNullOrBlank(),
        )
        if (launched) {
            env.logDiagnostic("Breeno[$stage] intercepted ${cls.substringAfterLast('.')} -> Theta (${mode.wireValue})")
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
        val mode = ColorOsSuiteConfig.readFromResolver(activity.contentResolver).directMode
        if (mode == WakeupMode.OFF) return
        if (!debouncer.tryAcquire()) {
            runCatching { activity.finish() }
            return
        }
        val text = ColorDirectPolicy.extractDirectText(intent)
        val launched = ColorOsSuiteConfig.launchTheta(env, activity, mode, initialText = text, autoSend = false)
        if (launched) {
            env.logDiagnostic("ColorDirect[$stage] intercepted ${cls.substringAfterLast('.')} -> Theta (${mode.wireValue})")
            runCatching { activity.finish() }
        }
    }
}

/**
 * Intercepts ColorOS SystemUI bottom-bar / corner assistant gestures (`AssistManager.startAssist`)
 * and wakes Theta with optional native ColorOS `VibrationHelper` haptic feedback.
 * Strictly wakes Theta — never Google/Gemini.
 */
internal object SystemUiNavAssistHook {
    private const val ASSIST_MANAGER = "com.android.systemui.assist.AssistManager"
    private const val OPLUS_VIBRATION_HELPER = "com.oplus.systemui.navigationbar.gesture.VibrationHelper"
    private val debouncer = TriggerDebouncer(minIntervalMs = 700L)

    fun install(env: HookEnvironment): Int {
        val count = HookReflect.beforeOverloadsOrSingle(
            env = env,
            className = ASSIST_MANAGER,
            methodName = "startAssist",
            fallbackParams = listOf("android.os.Bundle"),
        ) { call ->
            val ctx = (HookReflect.findFieldValue(call.thisObject, "mContext") as? Context)
                ?: (env.appContext as? Context)
                ?: return@beforeOverloadsOrSingle
            val cfg = ColorOsSuiteConfig.readFromResolver(ctx.contentResolver)
            if (cfg.sysuiNavMode == WakeupMode.OFF) return@beforeOverloadsOrSingle
            if (!debouncer.tryAcquire()) {
                call.returnEarly(null)
                return@beforeOverloadsOrSingle
            }
            val bundle = call.args.firstOrNull() as? Bundle
            val initialText = bundle?.getString(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
            if (cfg.sysuiHaptic) {
                triggerOplusNavVibration(ctx, env.classLoader)
            }
            val launched = ColorOsSuiteConfig.launchTheta(env, ctx, cfg.sysuiNavMode, initialText = initialText)
            if (launched) {
                env.logDiagnostic("SystemUI[startAssist] launched Theta mode=${cfg.sysuiNavMode.wireValue}")
                call.returnEarly(null)
            }
        }
        env.logDiagnostic("SystemUiNavAssistHook installed=$count")
        return count
    }

    private fun triggerOplusNavVibration(context: Context, loader: ClassLoader?) {
        runCatching {
            val clazz = Class.forName(OPLUS_VIBRATION_HELPER, false, loader ?: context.classLoader)
            val instance = clazz.methods.firstOrNull {
                it.name == "getInstance" && it.parameterCount == 1
            }?.invoke(null, context) ?: return
            val vibrate = clazz.methods.firstOrNull {
                it.name == "vibrateCustomized" && it.parameterCount in 1..2
            } ?: return
            if (vibrate.parameterCount == 1) vibrate.invoke(instance, 0)
            else vibrate.invoke(instance, 0, true)
        }
    }
}
