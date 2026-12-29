package io.github.bytejuno.theta.plugin.coloros.hook

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import android.provider.Settings

internal object WakeupHaptic {
    // A successful void OEM call can be a stub. Prefer the public API in the hooked process.
    fun request(context: Context, enabled: Boolean = true, fallback: () -> Boolean): String = dispatch(
        enabled,
        systemEnabled = {
            Settings.System.getInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0
        },
        vibrate = { vibrateIfPermitted(context) },
        fallback = fallback,
    )

    // Lint checks the plugin manifest, but only the calling process can grant this permission.
    @SuppressLint("MissingPermission")
    private fun vibrateIfPermitted(context: Context): Boolean {
        if (context.checkSelfPermission(Manifest.permission.VIBRATE) != PackageManager.PERMISSION_GRANTED) return false
        val motor = context.getSystemService(VibratorManager::class.java)?.defaultVibrator ?: return false
        if (!motor.hasVibrator()) return false
        motor.vibrate(
            VibrationEffect.createOneShot(35L, VibrationEffect.DEFAULT_AMPLITUDE),
            VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH),
        )
        return true
    }

    fun dispatch(
        enabled: Boolean,
        systemEnabled: () -> Boolean,
        vibrate: () -> Boolean,
        fallback: () -> Boolean,
    ): String {
        if (!enabled) return "plugin-off"
        val allowed = runCatching(systemEnabled).getOrElse { return "setting-error:${it.javaClass.simpleName}" }
        if (!allowed) return "system-off"
        val attempt = runCatching(vibrate)
        if (attempt.getOrDefault(false)) return "touch-requested"
        val reason = attempt.exceptionOrNull()?.javaClass?.simpleName ?: "no-vibrator"
        return if (runCatching(fallback).getOrDefault(false)) "native-requested:$reason" else "failed:$reason"
    }
}
