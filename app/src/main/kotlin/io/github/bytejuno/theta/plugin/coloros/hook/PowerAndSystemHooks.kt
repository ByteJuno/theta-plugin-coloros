package io.github.bytejuno.theta.plugin.coloros.hook

import android.content.Context
import android.database.ContentObserver
import android.hardware.display.VirtualDisplayConfig
import android.os.Binder
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.provider.Settings
import io.github.bytejuno.theta.plugin.coloros.ColorOsSuiteConfig
import io.github.bytejuno.theta.plugin.coloros.TriggerDebouncer
import io.github.bytejuno.theta.plugin.coloros.WakeupMode
import io.github.bytejuno.thetacore.sdk.HookEnvironment
import io.github.bytejuno.thetacore.sdk.HookMethodCallback
import java.lang.reflect.Field
import java.util.concurrent.atomic.AtomicBoolean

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

    fun findSystemContext(): Context? = runCatching {
        val atClass = Class.forName("android.app.ActivityThread")
        val current = atClass.getMethod("currentActivityThread").invoke(null) ?: return null
        atClass.getMethod("getSystemContext").invoke(current) as? Context
    }.getOrNull()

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
 * ColorOS system_server long-press power key hook:
 * intercepts PhoneWindowManagerExtImpl.startSpeech and OplusSpeechHandler.handleMessage
 * to wake Theta directly without triggering Breeno or showing the shutdown dialog.
 */
internal object PowerKeyWakeupHook {
    private const val PWM_EXT = "com.android.server.policy.PhoneWindowManagerExtImpl"
    private const val SPEECH_HANDLER = "com.android.server.policy.PhoneWindowManagerExtImpl\$OplusSpeechHandler"
    private const val HAPTIC_REASON = "Theta - Power Assist"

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
            val outer = HookReflect.findFieldValue(call.thisObject, "this\$0")
            val pwm = HookReflect.findFieldValue(outer, "mPhoneWindowManager")
                ?: HookReflect.findFieldValue(call.thisObject, "mPhoneWindowManager")
            val ctx = (HookReflect.findFieldValue(pwm, "mContext") as? Context) ?: HookReflect.findSystemContext()
            val mode = ColorOsSuiteConfig.readFromResolver(ctx?.contentResolver).powerMode
            if (mode == WakeupMode.OFF || ctx == null) return@beforeOverloadsOrSingle

            if (debouncer.tryAcquire()) {
                val launched = ColorOsSuiteConfig.launchTheta(env, ctx, mode)
                if (launched) {
                    HookReflect.setBooleanField(outer, "mSpeechLongPressHandled", true)
                    triggerHapticIfAvailable(pwm)
                    env.logDiagnostic("PowerKey[handler msg=${msg.what}] launched Theta mode=${mode.wireValue}")
                    call.returnEarly(null)
                }
            } else {
                // Suppress duplicate speech handler wakeups inside debounce window.
                call.returnEarly(null)
            }
        }

        count += HookReflect.beforeOverloadsOrSingle(
            env = env,
            className = PWM_EXT,
            methodName = "startSpeech",
            fallbackParams = listOf("int", "int", "long"),
        ) { call ->
            val pwm = HookReflect.findFieldValue(call.thisObject, "mPhoneWindowManager")
            val ctx = (HookReflect.findFieldValue(pwm, "mContext") as? Context) ?: HookReflect.findSystemContext()
            val mode = ColorOsSuiteConfig.readFromResolver(ctx?.contentResolver).powerMode
            if (mode == WakeupMode.OFF || ctx == null) return@beforeOverloadsOrSingle

            if (debouncer.tryAcquire()) {
                val launched = ColorOsSuiteConfig.launchTheta(env, ctx, mode)
                if (launched) {
                    HookReflect.setBooleanField(call.thisObject, "mSpeechLongPressHandled", true)
                    triggerHapticIfAvailable(pwm)
                    env.logDiagnostic("PowerKey[startSpeech] launched Theta mode=${mode.wireValue}")
                    call.returnEarly(null)
                }
            } else {
                call.returnEarly(null)
            }
        }

        env.logDiagnostic("PowerKeyWakeupHook installed=$count")
        return count
    }

    private fun triggerHapticIfAvailable(pwm: Any?) {
        if (pwm == null) return
        runCatching {
            val wrapper = pwm.javaClass.methods.firstOrNull { it.name == "getWrapper" && it.parameterCount == 0 }?.invoke(pwm)
            val feedback = wrapper?.javaClass?.methods?.firstOrNull {
                it.name == "performHapticFeedback" && it.parameterCount == 2
            }
            feedback?.invoke(wrapper, 0, HAPTIC_REASON)
        }
    }
}

/**
 * Pure helper computing whether a VirtualDisplay creation or permission check belongs to Theta's
 * background automation display ("Theta background").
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
 * ColorOS DisplayManagerService & ActivityTaskManagerService compatibility patch for Theta's
 * background virtual display ("Theta background"). Preserves trusted touch/own-content flags and
 * avoids OEM permission/focus blocks when running background UI tasks.
 */
@android.annotation.SuppressLint("NewApi", "WrongConstant")
internal object VirtualDisplayPatchHook {
    private const val DMS_CLASS = "com.android.server.display.DisplayManagerService"
    private const val DMS_BINDER = "com.android.server.display.DisplayManagerService\$BinderService"
    private const val ATMS_CLASS = "com.android.server.wm.ActivityTaskManagerService"

    private val inThetaCreate = ThreadLocal<Boolean>()

    fun install(env: HookEnvironment): Int {
        var count = 0

        count += HookReflect.beforeOverloadsOrSingle(
            env = env,
            className = DMS_BINDER,
            methodName = "createVirtualDisplay",
        ) { call ->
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
            val upgraded = upgradeConfig(cfg)
            if (upgraded != null) {
                call.args[configIdx] = upgraded
                inThetaCreate.set(true)
                env.logDiagnostic("VirtualDisplay upgraded flags for '${cfg.name}' (uid=$uid)")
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

        count += HookReflect.beforeOverloadsOrSingle(
            env = env,
            className = ATMS_CLASS,
            methodName = "moveRootTaskToDisplay",
            fallbackParams = listOf("int", "int"),
        ) { call ->
            val ctx = HookReflect.findSystemContext()
            if (!ColorOsSuiteConfig.readFromResolver(ctx?.contentResolver).virtualDisplayPatchEnabled) {
                return@beforeOverloadsOrSingle
            }
            val uid = Binder.getCallingUid()
            if (uid == 0 || uid == 2000) {
                val targetDisplayId = (call.args.getOrNull(1) as? Int) ?: return@beforeOverloadsOrSingle
                if (targetDisplayId > 0) {
                    env.logDiagnostic("VirtualDisplay ATMS moveRootTaskToDisplay(display=$targetDisplayId, uid=$uid)")
                }
            }
        }

        env.logDiagnostic("VirtualDisplayPatchHook installed=$count")
        return count
    }

    @android.annotation.SuppressLint("WrongConstant")
    private fun upgradeConfig(original: VirtualDisplayConfig): VirtualDisplayConfig? = runCatching {
        val nextFlags = VirtualDisplayPatchPolicy.computeUpgradedFlags(original.flags)
        if (nextFlags == original.flags) return null
        val builder = VirtualDisplayConfig.Builder(original.name, original.width, original.height, original.densityDpi)
            .setFlags(nextFlags)
        original.surface?.let { builder.setSurface(it) }
        builder.build()
    }.getOrNull()
}

/**
 * Pure helper maintaining Theta's AccessibilityService entry inside Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES.
 */
internal object AccessibilityGuardPolicy {
    fun containsThetaService(rawServices: String?): Boolean {
        if (rawServices.isNullOrBlank()) return false
        return rawServices.split(':').any { entry ->
            val trimmed = entry.trim()
            trimmed == ColorOsSuiteConfig.THETA_A11Y_COMPONENT ||
                trimmed == "${ColorOsSuiteConfig.THETA_PACKAGE}/.screen.ThetaAccessibilityService"
        }
    }

    fun ensureThetaServicePresent(rawServices: String?): String {
        if (containsThetaService(rawServices)) return rawServices.orEmpty()
        val existing = rawServices.orEmpty().split(':').map { it.trim() }.filter { it.isNotEmpty() }
        return (existing + ColorOsSuiteConfig.THETA_A11Y_COMPONENT).joinToString(":")
    }
}

/**
 * System-level AccessibilityService guard inside system_server:
 * watches Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES and restores ThetaAccessibilityService
 * if ColorOS background memory cleaner strips it unexpectedly.
 */
internal object AccessibilityGuardHook {
    private const val SYSTEM_SERVER = "com.android.server.SystemServer"
    private val observerStarted = AtomicBoolean(false)

    fun install(env: HookEnvironment): Int {
        val installed = HookReflect.afterOverloadsOrSingle(
            env = env,
            className = SYSTEM_SERVER,
            methodName = "startOtherServices",
        ) {
            startObserverOnce(env)
        }
        // If SystemServer already booted when attached, try registering immediately as well.
        if (HookReflect.findSystemContext() != null) {
            startObserverOnce(env)
        }
        env.logDiagnostic("AccessibilityGuardHook installed=$installed")
        return installed
    }

    private fun startObserverOnce(env: HookEnvironment) {
        if (!observerStarted.compareAndSet(false, true)) return
        runCatching {
            val ctx = HookReflect.findSystemContext() ?: run {
                observerStarted.set(false)
                return
            }
            val looper = Looper.getMainLooper() ?: return
            val handler = Handler(looper)
            val observer = object : ContentObserver(handler) {
                override fun onChange(selfChange: Boolean) {
                    enforceIfNeeded(ctx, env)
                }
            }
            val uri = Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ctx.contentResolver.registerContentObserver(uri, false, observer)
            handler.postDelayed({ enforceIfNeeded(ctx, env) }, 12_000L)
            env.logDiagnostic("AccessibilityGuard observer registered in system_server")
        }.onFailure {
            observerStarted.set(false)
            env.logDiagnostic("AccessibilityGuard observer failed: ${it.javaClass.simpleName}")
        }
    }

    private fun enforceIfNeeded(ctx: Context, env: HookEnvironment) {
        runCatching {
            val resolver = ctx.contentResolver
            val settings = ColorOsSuiteConfig.readFromResolver(resolver)
            if (!settings.a11yGuardEnabled) return
            if (ColorOsSuiteConfig.parseFlag(ColorOsSuiteConfig.readSetting(resolver, ColorOsSuiteConfig.KEY_A11Y_USER_DISABLED), false)) {
                return
            }
            val current = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            if (AccessibilityGuardPolicy.containsThetaService(current)) return
            val restored = AccessibilityGuardPolicy.ensureThetaServicePresent(current)
            val token = Binder.clearCallingIdentity()
            try {
                Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, restored)
                Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
                env.logDiagnostic("AccessibilityGuard restored ThetaAccessibilityService after OEM cleanup")
            } finally {
                Binder.restoreCallingIdentity(token)
            }
        }
    }
}
