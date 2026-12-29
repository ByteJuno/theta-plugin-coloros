package io.github.bytejuno.theta.plugin.coloros

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.util.Locale

internal object ColorOsL10n {
    fun resolveLocale(context: Context? = null): Locale {
        if (context != null) {
            val appLocales = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.getSystemService(LocaleManager::class.java)?.applicationLocales
                } else {
                    null
                }
            }.getOrNull()
            if (appLocales != null && !appLocales.isEmpty) {
                appLocales[0]?.let { return it }
            }
            val cfgLocales = runCatching { context.resources?.configuration?.locales }.getOrNull()
            if (cfgLocales != null && !cfgLocales.isEmpty) {
                cfgLocales[0]?.let { return it }
            }
        }
        return Locale.getDefault()
    }

    fun isChinese(locale: Locale = Locale.getDefault()): Boolean =
        locale.language.equals("zh", ignoreCase = true)

    fun isChinese(context: Context?): Boolean = isChinese(resolveLocale(context))

    fun tr(zh: String, en: String, context: Context? = null): String =
        if (isChinese(context)) zh else en

    @Composable
    fun isChineseUi(): Boolean {
        val config = LocalConfiguration.current
        val context = LocalContext.current
        val appLocales = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.getSystemService(LocaleManager::class.java)?.applicationLocales
            } else {
                null
            }
        }.getOrNull()
        val locale = when {
            appLocales != null && !appLocales.isEmpty -> appLocales[0] ?: Locale.getDefault()
            !config.locales.isEmpty -> config.locales[0] ?: Locale.getDefault()
            else -> Locale.getDefault()
        }
        return isChinese(locale)
    }

    fun settingsTitle(context: Context? = null): String =
        tr("ColorOS 深度集成套件", "ColorOS Deep Integration Suite", context)

    fun settingsSummary(context: Context? = null): String = tr(
        "电源键、小布、识屏直达、虚拟屏补丁、闪记与个人资料（唤醒目标与无障碍保活沿用 Theta 内置设置）",
        "Power key, Breeno, Direct capture, Virtual Display patch, AI Memory & personal tools (wake destination & keep-alive follow Theta settings)",
        context,
    )
}

@Composable
internal fun colorOsUiTr(zh: String, en: String): String =
    if (ColorOsL10n.isChineseUi()) zh else en
