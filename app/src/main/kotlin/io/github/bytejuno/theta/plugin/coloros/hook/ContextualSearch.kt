package io.github.bytejuno.theta.plugin.coloros.hook

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import io.github.bytejuno.theta.plugin.coloros.ColorOsSuiteSettings

internal enum class NavigationAction { ORIGINAL, THETA, CIRCLE }

internal fun navigationAction(settings: ColorOsSuiteSettings, source: String): NavigationAction = when {
    source == "onLongPressed" && settings.circleSearch -> NavigationAction.CIRCLE
    settings.sysuiNavEnabled -> NavigationAction.THETA
    else -> NavigationAction.ORIGINAL
}

/** Ask the existing SystemUI service to start contextual search. No screen data or assistant
 * extras are collected by the plugin. Missing APIs or denied permission leave the OEM action intact. */
internal object ContextualSearch {
    private const val GOOGLE = "com.google.android.googlequicksearchbox"
    private const val ACTION = "android.app.contextualsearch.action.LAUNCH_CONTEXTUAL_SEARCH"
    // ContextualSearchManager.ENTRYPOINT_LONG_PRESS_NAV_HANDLE (not the home button).
    private const val LONG_PRESS_NAVIGATION = 1

    fun start(context: Context): Boolean = runCatching {
        // The framework call can be one-way. Check the caller and configured provider first.
        if (context.checkSelfPermission("android.permission.ACCESS_CONTEXTUAL_SEARCH") !=
            PackageManager.PERMISSION_GRANTED) return false
        val config = context.resources.getIdentifier("config_defaultContextualSearchPackageName", "string", "android")
        if (config == 0 || !isGoogleProvider(context.getString(config))) return false
        val intent = Intent(ACTION).setPackage(GOOGLE)
        @Suppress("DEPRECATION")
        val targets = context.packageManager.queryIntentActivities(intent, 0)
        if (targets.none { it.activityInfo?.packageName == GOOGLE }) return false
        val manager = context.getSystemService("contextual_search") ?: return false
        invoke(manager)
    }.getOrDefault(false)

    internal fun isGoogleProvider(provider: String) = provider == GOOGLE

    internal fun invoke(manager: Any): Boolean = runCatching {
        val start = manager.javaClass.getMethod("startContextualSearch", Integer.TYPE)
        when (start.returnType) {
            Void.TYPE -> { start.invoke(manager, LONG_PRESS_NAVIGATION); true }
            java.lang.Boolean.TYPE -> start.invoke(manager, LONG_PRESS_NAVIGATION) == true
            else -> false
        }
    }.getOrDefault(false)
}
