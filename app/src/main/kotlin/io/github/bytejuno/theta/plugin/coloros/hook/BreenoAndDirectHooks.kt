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

    fun shouldIntercept(activityClassName: String, intentAction: String?): Boolean {
        val lowerClass = activityClassName.lowercase(Locale.ROOT)
        if (ignoredKeywords.any { it in lowerClass }) return false
        // The package itself contains both "speech" and "assist". A launcher or normal chat
        // must never count as a wakeup, even if its component name sounds assistant-related.
        return when (intentAction) {
            Intent.ACTION_ASSIST, Intent.ACTION_VOICE_COMMAND, "android.intent.action.VOICE_ASSIST" -> true
            null -> activityClassName == "${ColorOsSuiteConfig.TARGET_BREENO}.aichat.WakeupActivity"
            else -> false
        }
    }

    fun extractQuery(intent: Intent): String? = WakeupText.voice { key ->
        intent.getCharSequenceExtra(key)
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
            if (!activity.isFinishing && call.args.firstOrNull() == null) {
                maybeIntercept(env, activity, activity.intent, "onCreate")
            }
        }

        count += HookReflect.beforeOverloadsOrSingle(
            env = env,
            className = "android.app.Activity",
            methodName = "onNewIntent",
            fallbackParams = listOf("android.content.Intent"),
        ) { call ->
            val activity = call.thisObject as? Activity ?: return@beforeOverloadsOrSingle
            val intent = call.args.firstOrNull() as? Intent ?: return@beforeOverloadsOrSingle
            maybeIntercept(env, activity, intent, "onNewIntent")
        }

        env.logDiagnostic("BreenoWakeupHook installed=$count")
        return count
    }

    private fun maybeIntercept(env: HookEnvironment, activity: Activity, intent: Intent?, stage: String) {
        if (activity.packageName != ColorOsSuiteConfig.TARGET_BREENO) return
        val cls = activity.javaClass.name
        if (intent == null || !BreenoActivityPolicy.shouldIntercept(cls, intent.action)) return
        val cfg = ColorOsSuiteConfig.readFromResolver(activity.contentResolver)
        if (!cfg.breenoEnabled) return
        val launched = debouncer.launch {
            // Intent extras alone don't authenticate the origin of a transcript. Keep it editable.
            ColorOsSuiteConfig.launchWakeup(env, activity, BreenoActivityPolicy.extractQuery(intent), autoSend = false)
        }
        if (launched) {
            env.logDiagnostic("Breeno[$stage] intercepted ${cls.substringAfterLast('.')} -> Theta")
            runCatching { activity.finish() }
        }
    }
}

/** Pure intent classification for ColorOS Direct / 识屏 (`com.coloros.colordirectservice`). */
internal object ColorDirectPolicy {
    fun isScreenCollectTrigger(className: String, intent: Intent?): Boolean =
        collect(className, intent) != null

    @Suppress("DEPRECATION")
    fun collect(className: String, intent: Intent?): DirectGesture? {
        if (intent == null || !DirectGesture.isCollectActivity(className)) return null
        val ext = runCatching {
            intent.getStringExtra("directExt")?.takeIf { it.isNotBlank() } ?: run {
                // OEM builds parcel this extra differently. Validate its exact runtime type
                // before touching the OEM getter, even on Android 13's untyped fallback.
                val info = intent.extras?.get("startInfo") ?: return null
                DirectGesture.extensionFrom(info)
            }
        }.getOrNull() ?: return null
        return DirectGesture.parse(ext) { key ->
            intent.getCharSequenceExtra(key)
        }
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
            if (!activity.isFinishing && call.args.firstOrNull() == null) {
                maybeIntercept(env, activity, activity.intent, "onCreate")
            }
        }

        count += HookReflect.beforeOverloadsOrSingle(
            env = env,
            className = "android.app.Activity",
            methodName = "onNewIntent",
            fallbackParams = listOf("android.content.Intent"),
        ) { call ->
            val activity = call.thisObject as? Activity ?: return@beforeOverloadsOrSingle
            val intent = call.args.firstOrNull() as? Intent ?: return@beforeOverloadsOrSingle
            maybeIntercept(env, activity, intent, "onNewIntent")
        }

        env.logDiagnostic("ColorDirectHook installed=$count")
        return count
    }

    private fun maybeIntercept(env: HookEnvironment, activity: Activity, intent: Intent?, stage: String) {
        if (activity.packageName != ColorOsSuiteConfig.TARGET_COLOR_DIRECT) return
        val cls = activity.javaClass.name
        val gesture = ColorDirectPolicy.collect(cls, intent) ?: return
        if (!ColorOsSuiteConfig.readFromResolver(activity.contentResolver).directEnabled) return
        val launched = debouncer.launch {
            ColorOsSuiteConfig.launchWakeup(env, activity, initialText = gesture.text, autoSend = false)
        }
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
    const val OCR_BUSINESS = "com.oplus.systemui.navigationbar.ocrscreen.OplusOcrScreenBusiness"
    private val mangledAssist = Regex("startAssist\\$[0-9]+")

    fun matches(className: String, methodName: String): Boolean = when (className) {
        ASSIST_MANAGER -> methodName == "startAssist" ||
            methodName == "startAssistInternal" ||
            mangledAssist.matches(methodName)
        NAV_BAR_HELPER -> methodName == "startAssistant"
        OCR_BUSINESS -> methodName == "onLongPressed"
        else -> false
    }
}

/**
 * Intercepts ColorOS SystemUI bottom-bar / corner assistant gestures (`AssistManager` entry points
 * and `NavBarHelper.startAssistant`) and wakes Theta with optional native ColorOS `VibrationHelper`
 * haptic feedback. The optional long-press action is independent of the corner assistant.
 */
internal object SystemUiNavAssistHook {
    private val circleDebouncer = TriggerDebouncer(minIntervalMs = 700L)
    private const val OPLUS_VIBRATION_HELPER = "com.oplus.systemui.navigationbar.gesture.VibrationHelper"
    private val debouncer = TriggerDebouncer(minIntervalMs = 700L)

    private val hookClasses = listOf(
        SystemUiAssistantHookPolicy.OCR_BUSINESS,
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
                .filter {
                    it.returnType == Void.TYPE && SystemUiAssistantHookPolicy.matches(className, it.name) &&
                        (className != SystemUiAssistantHookPolicy.OCR_BUSINESS || it.parameterCount == 0)
                }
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
                    env.beforeDeclaredMethod(method) { call -> onAssistEntry(env, call, method.name) }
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

    private fun onAssistEntry(env: HookEnvironment, call: HookCall, source: String) {
        val args = call.args
        val target = call.thisObject
        val context = (args.firstOrNull { it is Context } as? Context)
            ?: (HookReflect.findFieldValue(target, "mContext", "context", "mOcrContext") as? Context)
            ?: runCatching { target?.javaClass?.getMethod("getContext")?.invoke(target) as? Context }.getOrNull()
            ?: (env.appContext as? Context)
            ?: return
        val cfg = ColorOsSuiteConfig.readFromResolver(context.contentResolver)
        when (navigationAction(cfg, source)) {
            NavigationAction.ORIGINAL -> return
            NavigationAction.CIRCLE -> {
                val launched = circleDebouncer.launch { ContextualSearch.start(context) }
                if (launched) call.returnEarly(null)
                else env.logDiagnostic("Contextual search unavailable; kept original navigation action")
                return
            }
            NavigationAction.THETA -> Unit
        }
        val bundle = args.firstOrNull { it is Bundle } as? Bundle
        val initialText = bundle?.getCharSequence(Intent.EXTRA_TEXT)?.take(4000)?.toString()?.takeIf { it.isNotBlank() }
        val handled = debouncer.launch {
            if (!ColorOsSuiteConfig.launchWakeup(env, context, initialText = initialText)) return@launch false
            val haptic = WakeupHaptic.request(context, cfg.sysuiHaptic) {
                triggerOplusNavVibration(context, env.classLoader)
            }
            env.logDiagnostic("SystemUI[$source] launched Theta haptic=$haptic")
            true
        }
        if (handled) call.returnEarly(null)
    }

    private fun triggerOplusNavVibration(context: Context, loader: ClassLoader?): Boolean {
        val clazz = Class.forName(OPLUS_VIBRATION_HELPER, false, loader ?: context.classLoader)
        val instance = clazz.getDeclaredMethod("getInstance", Context::class.java).apply { isAccessible = true }
            .invoke(null, context) ?: return false
        val ocr = runCatching {
            clazz.getDeclaredMethod("vibrateCustomized", Context::class.java, Integer.TYPE, java.lang.Boolean.TYPE)
        }.getOrNull()
        if (ocr != null) {
            ocr.isAccessible = true
            return ocr.invoke(instance, context, 1, false) != false
        }
        val vibrate = clazz.methods.firstOrNull {
            it.name == "vibrateCustomized" && (it.parameterTypes.contentEquals(arrayOf(Integer.TYPE)) ||
                it.parameterTypes.contentEquals(arrayOf(Integer.TYPE, java.lang.Boolean.TYPE)))
        } ?: return false
        val result = if (vibrate.parameterCount == 1) vibrate.invoke(instance, 0)
            else vibrate.invoke(instance, 0, true)
        return result != false
    }
}
