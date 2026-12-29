package io.github.bytejuno.theta.plugin.coloros.hook

import android.content.Context
import android.hardware.display.VirtualDisplayConfig
import android.os.Binder
import android.os.Build
import android.os.Message
import io.github.bytejuno.theta.plugin.coloros.ColorOsSuiteConfig
import io.github.bytejuno.theta.plugin.coloros.TriggerDebouncer
import io.github.bytejuno.thetacore.sdk.HookEnvironment
import io.github.bytejuno.thetacore.sdk.HookMethodCallback
import java.lang.reflect.Field

internal object HookReflect {
    fun findFieldValue(instance: Any?, vararg fieldNames: String): Any? {
        if (instance == null) return null
        for (name in fieldNames) {
            var current: Class<*>? = instance.javaClass
            while (current != null) {
                val field: Field? = runCatching { current.getDeclaredField(name) }.getOrNull()
                if (field != null) {
                    return runCatching {
                        field.isAccessible = true
                        field.get(instance)
                    }.getOrNull()
                }
                current = current.superclass
            }
        }
        return null
    }

    fun setBooleanField(instance: Any?, fieldName: String, value: Boolean): Boolean {
        if (instance == null) return false
        var current: Class<*>? = instance.javaClass
        while (current != null) {
            val field = runCatching { current.getDeclaredField(fieldName) }.getOrNull()
            if (field != null && (field.type == Boolean::class.javaPrimitiveType || field.type == Boolean::class.java)) {
                return runCatching {
                    field.isAccessible = true
                    field.setBoolean(instance, value)
                    true
                }.getOrDefault(false)
            }
            current = current.superclass
        }
        return false
    }

    /** Updates an existing int field in place so the rest of the object stays untouched. */
    fun setIntField(instance: Any?, fieldName: String, value: Int): Boolean {
        if (instance == null) return false
        var current: Class<*>? = instance.javaClass
        while (current != null) {
            val field = runCatching { current.getDeclaredField(fieldName) }.getOrNull()
            if (field != null && (field.type == Int::class.javaPrimitiveType || field.type == Int::class.java)) {
                return runCatching {
                    field.isAccessible = true
                    field.setInt(instance, value)
                    true
                }.getOrDefault(false)
            }
            current = current.superclass
        }
        return false
    }

    fun findSystemContext(): Context? = runCatching {
        val atClass = Class.forName("android.app.ActivityThread")
        val current = atClass.getMethod("currentActivityThread").invoke(null) ?: return null
        atClass.getMethod("getSystemContext").invoke(current) as? Context
    }.getOrNull()

    /**
     * ColorOS 17's PhoneWindowManagerExtImpl stores the real PhoneWindowManager in `mBase`
     * (declared type PhoneWindowManager) and/or `mObject` (Object); it has no `mPhoneWindowManager`.
     * Resolve the manager from whichever holder was hooked, with legacy field names as fallback.
     */
    fun findPhoneWindowManager(host: Any?): Any? {
        if (host == null) return null
        if (host.javaClass.name == PHONE_WINDOW_MANAGER_CLASS) return host
        for (name in arrayOf("mPhoneWindowManager", "mBase", "mObject")) {
            val value = findFieldValue(host, name) ?: continue
            if (value.javaClass.name == PHONE_WINDOW_MANAGER_CLASS) return value
        }
        val field = generateSequence<Class<*>>(host.javaClass) { it.superclass }
            .flatMap { it.declaredFields.asSequence() }
            .firstOrNull { it.type.name == PHONE_WINDOW_MANAGER_CLASS } ?: return null
        return runCatching { field.isAccessible = true; field.get(host) }.getOrNull()
    }

    /** Prefer the hooked policy holder's own context; fall back to system context. */
    fun findContext(host: Any?, pwm: Any?): Context? {
        (findFieldValue(host, "mContext") as? Context)?.let { return it }
        (findFieldValue(pwm, "mContext") as? Context)?.let { return it }
        return findSystemContext()
    }

    private const val PHONE_WINDOW_MANAGER_CLASS = "com.android.server.policy.PhoneWindowManager"

    fun beforeOverloadsOrSingle(
        env: HookEnvironment,
        className: String,
        methodName: String,
        fallbackParams: List<String> = emptyList(),
        callback: HookMethodCallback,
    ): Int {
        val multi = runCatching { env.beforeAllMethods(className, methodName, callback) }.getOrNull()
        if (multi != null && multi > 0) return multi
        return runCatching {
            env.beforeMethod(className, methodName, fallbackParams, callback)
            1
        }.getOrDefault(0)
    }


}

/**
 * ColorOS system_server long-press power key hook.
 *
 * Only the Breeno assist message (`what == 0x3f3`) is ever intercepted; all other handler messages
 * pass through untouched. Wake destination/auto-voice are decided by Theta's built-in
 * 「助手唤醒」 settings — this hook only decides whether the power key wakes Theta at all.
 * Touch feedback falls back to the real PhoneWindowManager (`mBase`).
 * If the dedicated Theta Power plugin has an active mode, this hook
 * automatically stands down so the power key is never handled twice.
 */
internal object PowerKeyWakeupHook {
    private const val PWM_EXT = "com.android.server.policy.PhoneWindowManagerExtImpl"
    private const val SPEECH_HANDLER = "$PWM_EXT\$OplusSpeechHandler"
    private const val ASSIST_MSG_WHAT = 0x3f3

    private val debouncer = TriggerDebouncer(minIntervalMs = 800L)

    fun install(env: HookEnvironment): Int {
        var count = 0

        count += HookReflect.beforeOverloadsOrSingle(
            env = env,
            className = SPEECH_HANDLER,
            methodName = "handleMessage",
            fallbackParams = listOf("android.os.Message"),
        ) { call ->
            val msg = call.args.firstOrNull() as? Message ?: return@beforeOverloadsOrSingle
            // Never swallow unrelated messages handled by OplusSpeechHandler.
            if (msg.what != ASSIST_MSG_WHAT) return@beforeOverloadsOrSingle
            val host = HookReflect.findFieldValue(call.thisObject, "this\$0") ?: call.thisObject
            val pwm = HookReflect.findPhoneWindowManager(host)
            val ctx = HookReflect.findContext(host, pwm) ?: return@beforeOverloadsOrSingle
            val resolver = ctx.contentResolver
            if (!ColorOsSuiteConfig.readFromResolver(resolver).powerEnabled) return@beforeOverloadsOrSingle
            if (ColorOsSuiteConfig.isThetaPowerPluginActive(resolver)) return@beforeOverloadsOrSingle

            if (handlePower(env, ctx, pwm, "handler")) call.returnEarly(null)
        }

        // Older firmware may have only startSpeech. Do not intercept both stages of one press.
        if (count == 0) {
            count += runCatching {
                env.beforeMethod(PWM_EXT, "startSpeech", listOf("int", "int", "long")) { call ->
                    val host = call.thisObject
                    if (HookReflect.findFieldValue(host, "mSpeechLongPressHandled") == true) return@beforeMethod
                    val pwm = HookReflect.findPhoneWindowManager(host)
                    val ctx = HookReflect.findContext(host, pwm) ?: return@beforeMethod
                    if (!ColorOsSuiteConfig.readFromResolver(ctx.contentResolver).powerEnabled ||
                        ColorOsSuiteConfig.isThetaPowerPluginActive(ctx.contentResolver)) return@beforeMethod
                    if (handlePower(env, ctx, pwm, "startSpeech")) {
                        HookReflect.setBooleanField(host, "mSpeechLongPressHandled", true)
                        call.returnEarly(null)
                    }
                }
                1
            }.getOrDefault(0)
        }

        env.logDiagnostic("PowerKeyWakeupHook installed=$count")
        return count
    }

    private fun handlePower(env: HookEnvironment, context: Context, pwm: Any?, source: String) = debouncer.launch {
        if (!ColorOsSuiteConfig.launchWakeup(env, context)) {
            env.logDiagnostic("PowerKey[$source] launch failed; using original handler")
            return@launch false
        }
        val haptic = PowerKeyHaptic.request(context, pwm)
        env.logDiagnostic("PowerKey[$source] launched Theta haptic=$haptic")
        true
    }
}

/**
 * Issues ColorOS' native long-press haptic.
 *
 * On ColorOS 17, [PhoneWindowManager] keeps its haptic bridge in the private `mWrapper` field
 * (exposed through `getWrapper()`), and `PhoneWindowManagerWrapper.performHapticFeedback(int, String)`
 * always returns Boolean false even though it already dispatched
 * `PhoneWindowManager.performHapticFeedback(int, String)` -> `Vibrator.performHapticFeedback(...)`.
 * Success therefore must be judged by "the call completed without throwing", never by the returned
 * boolean.
 *
 * Resolution order (first route that dispatches wins, so the vibrator is never triggered twice):
 *  1. `pwm.mWrapper` field / `getWrapper()` -> `performHapticFeedback(int, String)`
 *  2. `pwm.performHapticFeedback(int, String)` (and the 3-arg overload) via declared-method lookup
 *  3. `pwm.mVibrator.vibrate(VibrationEffect)` as a last resort
 */
internal object PowerKeyHaptic {
    const val EFFECT_LONG_PRESS = 0
    const val REASON = "Speech - Long Press"

    fun request(context: Context, pwm: Any?): String {
        var detail = ""
        val route = WakeupHaptic.request(context) {
            detail = invoke(pwm)
            !detail.startsWith("fail[")
        }
        return if (detail.isEmpty()) route else "$route:$detail"
    }

    fun invoke(pwm: Any?): String {
        if (pwm == null) return "fail[pwm=null]"
        val notes = ArrayList<String>(3)

        val wrapper = resolveWrapper(pwm, notes)
        if (wrapper != null) {
            val result = callPerformHaptic(wrapper, 2)
            if (result.startsWith("ok")) return "wrapper(${wrapper.javaClass.simpleName}):$result"
            notes.add("wrapper=$result")
        }

        val direct = callPerformHaptic(pwm, 2)
        if (direct.startsWith("ok")) return "pwm:$direct"
        notes.add("pwm=$direct")

        val vibrator = HookReflect.findFieldValue(pwm, "mVibrator")
        val fallback = vibrateDirect(vibrator)
        if (fallback.startsWith("ok")) return "vibrator:$fallback"
        notes.add("vibrator=$fallback")

        return "fail[" + notes.joinToString(",") + "]"
    }

    private fun resolveWrapper(pwm: Any, notes: MutableList<String>): Any? {
        HookReflect.findFieldValue(pwm, "mWrapper")?.let { return it }
        val getter = findDeclaredMethod(pwm.javaClass, "getWrapper")
        if (getter == null) {
            notes.add("mWrapper=missing")
            return null
        }
        return try {
            getter.isAccessible = true
            getter.invoke(pwm)
        } catch (t: Throwable) {
            notes.add("getWrapper=${describe(t)}")
            null
        }
    }

    private fun callPerformHaptic(target: Any, paramCount: Int): String {
        val method = if (paramCount == 3) {
            findDeclaredMethod(
                target.javaClass,
                "performHapticFeedback",
                Integer.TYPE,
                String::class.java,
                Integer.TYPE,
            )
        } else {
            findDeclaredMethod(
                target.javaClass,
                "performHapticFeedback",
                Integer.TYPE,
                String::class.java,
            )
        }
        if (method == null) {
            return if (paramCount == 2) callPerformHaptic(target, 3) else "noMethod(3)"
        }
        return try {
            method.isAccessible = true
            val result = if (paramCount == 3) {
                method.invoke(target, EFFECT_LONG_PRESS, REASON, 0)
            } else {
                method.invoke(target, EFFECT_LONG_PRESS, REASON)
            }
            // `false` is the normal ColorOS wrapper return value even when the haptic fired.
            "ok(ret=$result)"
        } catch (t: Throwable) {
            "exc:${describe(t)}"
        }
    }

    private fun vibrateDirect(vibrator: Any?): String {
        if (vibrator == null) return "null"
        val effect = runCatching {
            android.os.VibrationEffect.createOneShot(
                30L,
                android.os.VibrationEffect.DEFAULT_AMPLITUDE,
            )
        }.getOrNull() ?: return "noEffect"
        val method = findDeclaredMethod(
            vibrator.javaClass,
            "vibrate",
            android.os.VibrationEffect::class.java,
        ) ?: return "noMethod"
        return try {
            method.isAccessible = true
            method.invoke(vibrator, effect)
            "ok"
        } catch (t: Throwable) {
            "exc:${describe(t)}"
        }
    }

    private fun findDeclaredMethod(
        start: Class<*>,
        name: String,
        vararg params: Class<*>,
    ): java.lang.reflect.Method? {
        var current: Class<*>? = start
        while (current != null) {
            val found = runCatching { current!!.getDeclaredMethod(name, *params) }.getOrNull()
            if (found != null) return found
            current = current.superclass
        }
        return null
    }

    private fun describe(t: Throwable): String {
        val cause = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
        return cause.javaClass.simpleName
    }
}

/**
 * Pure helper computing whether a VirtualDisplay creation belongs to Theta's background automation
 * display ("Theta background").
 */
internal object VirtualDisplayPatchPolicy {
    private const val OWN_CONTENT_ONLY = 1 shl 3
    private const val SUPPORTS_TOUCH = 1 shl 6
    private const val DESTROY_CONTENT_ON_REMOVAL = 1 shl 8

    fun isThetaVirtualDisplayName(name: String?) = name == "Theta background"

    fun matchesCaller(uid: Int, pkg: String?, thetaUid: Int?): Boolean = when (uid) {
        0, 2000 -> pkg == "com.android.shell" || pkg == ColorOsSuiteConfig.THETA_PACKAGE
        else -> pkg == ColorOsSuiteConfig.THETA_PACKAGE && uid == thetaUid
    }

    // Never re-add TRUSTED after Theta retries an OS permission rejection.
    fun computeUpgradedFlags(currentFlags: Int): Int =
        currentFlags or OWN_CONTENT_ONLY or SUPPORTS_TOUCH or DESTROY_CONTENT_ON_REMOVAL
}

/** No thread flags or permission hooks: an exception in the original call must leave no state. */
internal object VirtualDisplayPatchHook {
    private const val DMS_BINDER = "com.android.server.display.DisplayManagerService\$BinderService"

    fun install(env: HookEnvironment): Int = HookReflect.beforeOverloadsOrSingle(
        env = env, className = DMS_BINDER, methodName = "createVirtualDisplay",
    ) { call ->
        val cfg = call.args.firstOrNull { it?.javaClass?.name == "android.hardware.display.VirtualDisplayConfig" }
            ?: return@beforeOverloadsOrSingle
        // Android 13 exposed this type only inside the framework. Skip unknown vendor layouts.
        val name = if (Build.VERSION.SDK_INT >= 34) (cfg as? VirtualDisplayConfig)?.name
            else HookReflect.findFieldValue(cfg, "mName", "name") as? String
        if (!VirtualDisplayPatchPolicy.isThetaVirtualDisplayName(name)) return@beforeOverloadsOrSingle
        val context = HookReflect.findSystemContext() ?: return@beforeOverloadsOrSingle
        val uid = Binder.getCallingUid()
        val pkg = call.args.filterIsInstance<String>().firstOrNull()
        val thetaUid = if (pkg == ColorOsSuiteConfig.THETA_PACKAGE) runCatching {
            context.packageManager.getApplicationInfo(ColorOsSuiteConfig.THETA_PACKAGE, 0).uid
        }.getOrNull() else null
        if (!VirtualDisplayPatchPolicy.matchesCaller(uid, pkg, thetaUid)) return@beforeOverloadsOrSingle
        if (!ColorOsSuiteConfig.readFromResolver(context.contentResolver).virtualDisplayPatchEnabled) {
            return@beforeOverloadsOrSingle
        }
        val current = if (Build.VERSION.SDK_INT >= 34) (cfg as? VirtualDisplayConfig)?.flags
            else HookReflect.findFieldValue(cfg, "mFlags", "flags") as? Int
        if (current == null) return@beforeOverloadsOrSingle
        val flags = VirtualDisplayPatchPolicy.computeUpgradedFlags(current)
        if (flags == current) return@beforeOverloadsOrSingle
        val patched = HookReflect.setIntField(cfg, "mFlags", flags) || HookReflect.setIntField(cfg, "flags", flags)
        env.logDiagnostic("VirtualDisplay in-place patch=$patched")
    }
}
