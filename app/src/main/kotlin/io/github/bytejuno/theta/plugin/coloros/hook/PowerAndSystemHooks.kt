package io.github.bytejuno.theta.plugin.coloros.hook

import android.content.Context
import android.hardware.display.VirtualDisplayConfig
import android.os.Binder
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
        return null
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

    fun afterOverloadsOrSingle(
        env: HookEnvironment,
        className: String,
        methodName: String,
        fallbackParams: List<String> = emptyList(),
        callback: HookMethodCallback,
    ): Int {
        val multi = runCatching { env.afterAllMethods(className, methodName, callback) }.getOrNull()
        if (multi != null && multi > 0) return multi
        return runCatching {
            env.afterMethod(className, methodName, fallbackParams, callback)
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

            if (!debouncer.tryAcquire()) {
                // Duplicate assist message from the same physical long press inside the debounce window.
                call.returnEarly(null)
                return@beforeOverloadsOrSingle
            }
            val launched = ColorOsSuiteConfig.launchWakeup(env, ctx)
            if (launched) {
                val haptic = PowerKeyHaptic.request(ctx, pwm)
                env.logDiagnostic("PowerKey[handler msg=0x${msg.what.toString(16)}] launched Theta haptic=$haptic")
                call.returnEarly(null)
            } else {
                env.logDiagnostic("PowerKey[handler] launch failed; leaving system handler untouched")
            }
        }

        count += HookReflect.beforeOverloadsOrSingle(
            env = env,
            className = PWM_EXT,
            methodName = "startSpeech",
            fallbackParams = listOf("int", "int", "long"),
        ) { call ->
            val host = call.thisObject
            val pwm = HookReflect.findPhoneWindowManager(host)
            val ctx = HookReflect.findContext(host, pwm) ?: return@beforeOverloadsOrSingle
            val resolver = ctx.contentResolver
            if (!ColorOsSuiteConfig.readFromResolver(resolver).powerEnabled) return@beforeOverloadsOrSingle
            if (ColorOsSuiteConfig.isThetaPowerPluginActive(resolver)) return@beforeOverloadsOrSingle

            if (!debouncer.tryAcquire()) {
                call.returnEarly(null)
                return@beforeOverloadsOrSingle
            }
            val launched = ColorOsSuiteConfig.launchWakeup(env, ctx)
            if (launched) {
                HookReflect.setBooleanField(host, "mSpeechLongPressHandled", true)
                val haptic = PowerKeyHaptic.request(ctx, pwm)
                env.logDiagnostic("PowerKey[startSpeech] launched Theta haptic=$haptic")
                call.returnEarly(null)
            } else {
                env.logDiagnostic("PowerKey[startSpeech] launch failed; leaving system handler untouched")
            }
        }

        env.logDiagnostic("PowerKeyWakeupHook installed=$count")
        return count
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
    const val REASON = "Theta - Power Assist"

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
    private const val DISPLAY_FLAG_PUBLIC = 1 shl 0
    private const val DISPLAY_FLAG_OWN_CONTENT_ONLY = 1 shl 3
    private const val DISPLAY_FLAG_TRUSTED = 1 shl 10
    private const val DISPLAY_FLAG_SUPPORTS_TOUCH = 1 shl 6
    private const val DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8

    fun isThetaVirtualDisplayName(name: String?): Boolean =
        name != null && name.startsWith("Theta", ignoreCase = true)

    fun isAuthorizedCallerPackage(pkg: String?): Boolean =
        pkg == ColorOsSuiteConfig.THETA_PACKAGE || pkg == "com.android.shell"

    fun computeUpgradedFlags(currentFlags: Int): Int =
        currentFlags or
            DISPLAY_FLAG_PUBLIC or
            DISPLAY_FLAG_OWN_CONTENT_ONLY or
            DISPLAY_FLAG_SUPPORTS_TOUCH or
            DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL or
            DISPLAY_FLAG_TRUSTED
}

/**
 * ColorOS DisplayManagerService compatibility patch for Theta's background virtual display.
 *
 * Flags are patched in place on the original [VirtualDisplayConfig] so name, surface, uniqueId,
 * systemDecorations and every other field survive untouched. Only if the in-place field update
 * fails do we fall back to rebuilding the config. The permission bypass is scoped strictly to the
 * createVirtualDisplay call on the current thread and is always cleared afterwards.
 */
@android.annotation.SuppressLint("NewApi", "WrongConstant")
internal object VirtualDisplayPatchHook {
    private const val DMS_CLASS = "com.android.server.display.DisplayManagerService"
    private const val DMS_BINDER = "com.android.server.display.DisplayManagerService\$BinderService"

    private val inThetaCreate = ThreadLocal<Boolean>()

    fun install(env: HookEnvironment): Int {
        var count = 0

        count += HookReflect.beforeOverloadsOrSingle(
            env = env,
            className = DMS_BINDER,
            methodName = "createVirtualDisplay",
        ) { call ->
            inThetaCreate.set(false)
            val ctx = HookReflect.findSystemContext()
            if (!ColorOsSuiteConfig.readFromResolver(ctx?.contentResolver).virtualDisplayPatchEnabled) {
                return@beforeOverloadsOrSingle
            }
            val configIdx = call.args.indexOfFirst { it is VirtualDisplayConfig }
            if (configIdx < 0) return@beforeOverloadsOrSingle
            val cfg = call.args[configIdx] as VirtualDisplayConfig
            val callerPkg = call.args.filterIsInstance<String>().firstOrNull()
            val uid = Binder.getCallingUid()
            val allowedCaller = uid == 0 || uid == 2000 || VirtualDisplayPatchPolicy.isAuthorizedCallerPackage(callerPkg)
            if (!allowedCaller || !VirtualDisplayPatchPolicy.isThetaVirtualDisplayName(cfg.name)) {
                return@beforeOverloadsOrSingle
            }
            val nextFlags = VirtualDisplayPatchPolicy.computeUpgradedFlags(cfg.flags)
            if (nextFlags == cfg.flags) return@beforeOverloadsOrSingle

            val patchedInPlace = HookReflect.setIntField(cfg, "mFlags", nextFlags) ||
                HookReflect.setIntField(cfg, "flags", nextFlags)
            if (patchedInPlace) {
                inThetaCreate.set(true)
                env.logDiagnostic("VirtualDisplay flags patched in place for '${cfg.name}' (uid=$uid)")
                return@beforeOverloadsOrSingle
            }
            val rebuilt = rebuildConfig(cfg, nextFlags)
            if (rebuilt != null) {
                call.args[configIdx] = rebuilt
                inThetaCreate.set(true)
                env.logDiagnostic("VirtualDisplay config rebuilt for '${cfg.name}' (uid=$uid)")
            } else {
                env.logDiagnostic("VirtualDisplay flag patch skipped for '${cfg.name}': unsupported config layout")
            }
        }

        count += HookReflect.afterOverloadsOrSingle(
            env = env,
            className = DMS_BINDER,
            methodName = "createVirtualDisplay",
        ) {
            inThetaCreate.remove()
        }

        count += HookReflect.beforeOverloadsOrSingle(
            env = env,
            className = DMS_CLASS,
            methodName = "checkCallingPermission",
            fallbackParams = listOf("java.lang.String", "java.lang.String"),
        ) { call ->
            if (inThetaCreate.get() == true) {
                call.returnEarly(true)
            }
        }

        env.logDiagnostic("VirtualDisplayPatchHook installed=$count")
        return count
    }

    @android.annotation.SuppressLint("WrongConstant")
    private fun rebuildConfig(original: VirtualDisplayConfig, nextFlags: Int): VirtualDisplayConfig? = runCatching {
        val builder = VirtualDisplayConfig.Builder(original.name, original.width, original.height, original.densityDpi)
            .setFlags(nextFlags)
        original.surface?.let { builder.setSurface(it) }
        builder.build()
    }.getOrNull()
}
