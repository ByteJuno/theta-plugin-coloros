package io.github.bytejuno.theta.plugin.coloros.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import io.github.bytejuno.theta.plugin.coloros.personal.AccessStore
import io.github.bytejuno.theta.plugin.coloros.personal.PersonalAccess
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.theta.plugin.coloros.ColorOsL10n
import io.github.bytejuno.theta.plugin.coloros.ColorOsSuiteConfig
import io.github.bytejuno.theta.plugin.coloros.ColorOsSuiteSettings
import io.github.bytejuno.theta.plugin.coloros.colorOsUiTr
import io.github.bytejuno.theta.plugin.coloros.memory.ColorOsMemoryBridgeClient
import io.github.bytejuno.theta.plugin.coloros.memory.ColorOsMemoryQueryEngine
import io.github.bytejuno.thetacore.sdk.HookRuntimeState
import io.github.bytejuno.thetacore.sdk.HookSlotStatus
import io.github.bytejuno.thetacore.sdk.PluginContext
import io.github.bytejuno.thetacore.sdk.TerminalMode
import io.github.bytejuno.thetacore.sdk.ui.ThetaCard
import io.github.bytejuno.thetacore.sdk.ui.ThetaDivider
import io.github.bytejuno.thetacore.sdk.ui.ThetaHintText
import io.github.bytejuno.thetacore.sdk.ui.ThetaLinearProgress
import io.github.bytejuno.thetacore.sdk.ui.ThetaLinkRow
import io.github.bytejuno.thetacore.sdk.ui.ThetaPrimaryButton
import io.github.bytejuno.thetacore.sdk.ui.ThetaSecondaryButton
import io.github.bytejuno.thetacore.sdk.ui.ThetaSectionTitle
import io.github.bytejuno.thetacore.sdk.ui.ThetaSettingsPage
import io.github.bytejuno.thetacore.sdk.ui.ThetaStatusBadge
import io.github.bytejuno.thetacore.sdk.ui.ThetaSwitchRow
import io.github.bytejuno.thetacore.sdk.ui.ThetaText
import io.github.bytejuno.thetacore.sdk.ui.ThetaTextRole
import io.github.bytejuno.thetacore.sdk.ui.ThetaTonalButton
import io.github.bytejuno.thetacore.sdk.ui.ThetaUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.json.JSONObject

private enum class ColorOsRoute {
    HOME,
    WAKEUP,
    SYSTEM_GUARDS,
    AI_MEMORY,
    DIAGNOSTICS,
}

@Composable
internal fun ColorOsSettingsScreen(
    context: PluginContext,
    memoryClient: ColorOsMemoryBridgeClient,
) {
    val scope = rememberCoroutineScope()
    var route by rememberSaveable { mutableStateOf(ColorOsRoute.HOME) }
    var settings by remember { mutableStateOf(ColorOsSuiteSettings()) }
    var slotStatuses by remember { mutableStateOf<Map<String, HookSlotStatus>>(emptyMap()) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var noticeError by remember { mutableStateOf(false) }
    var memoryProbeResult by remember { mutableStateOf<String?>(null) }
    var memoryProbeOk by remember { mutableStateOf(true) }
    var thetaPowerActive by remember { mutableStateOf(false) }

    fun showNotice(message: String, isError: Boolean = false) {
        notice = message
        noticeError = isError
    }

    LaunchedEffect(notice) {
        if (notice != null && !noticeError) {
            delay(2_800L)
            notice = null
        }
    }

    fun copyText(label: String, value: String) {
        if (value.isBlank()) return
        val cm = context.appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("ColorOS Suite", value))
        showNotice(ColorOsL10n.tr("已复制 $label", "Copied $label", context.appContext))
    }

    suspend fun loadSettingsViaRoot(): Pair<ColorOsSuiteSettings, Boolean> = withContext(Dispatchers.IO) {
        val keys = listOf(
            ColorOsSuiteConfig.KEY_POWER_MODE,
            ColorOsSuiteConfig.KEY_BREENO_MODE,
            ColorOsSuiteConfig.KEY_DIRECT_MODE,
            ColorOsSuiteConfig.KEY_SYSUI_NAV_MODE,
            ColorOsSuiteConfig.KEY_CIRCLE_SEARCH,
            ColorOsSuiteConfig.KEY_SYSUI_HAPTIC,
            ColorOsSuiteConfig.KEY_VDISPLAY_PATCH,
            ColorOsSuiteConfig.KEY_AIMEMORY_ENABLED,
            ColorOsSuiteConfig.KEY_THETA_POWER_PLUGIN,
        )
        val cmd = keys.joinToString("; ") { key ->
            "printf '%s=' '$key'; ${ColorOsSuiteConfig.buildSecureGetCommand(key)}"
        }
        val res = runCatching { context.terminal.exec(cmd, mode = TerminalMode.ROOT, timeoutMs = 10_000L) }.getOrNull()
        if (res != null && res.isSuccess) {
            val map = buildMap {
                res.stdout.lineSequence().forEach { line ->
                    val eq = line.indexOf('=')
                    if (eq > 0) {
                        val k = line.substring(0, eq).trim()
                        val v = line.substring(eq + 1).trim().takeUnless { it == "null" }
                        put(k, v)
                    }
                }
            }
            ColorOsSuiteConfig.readSnapshot { map[it] } to
                ColorOsSuiteConfig.isThetaPowerPluginActive { map[it] }
        } else {
            val resolver = context.appContext.contentResolver
            ColorOsSuiteConfig.readFromResolver(resolver) to
                ColorOsSuiteConfig.isThetaPowerPluginActive(resolver)
        }
    }

    fun refreshAll(showFeedback: Boolean = false) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val (loadedSettings, powerActive) = loadSettingsViaRoot()
                settings = loadedSettings
                thetaPowerActive = powerActive
                val list = withContext(Dispatchers.IO) {
                    runCatching { context.hooks.refresh() }.getOrDefault(emptyList())
                }
                slotStatuses = list.filter { it.id == ColorOsSuiteConfig.PLUGIN_ID }
                    .associateBy { it.target }
                if (showFeedback) showNotice(
                    ColorOsL10n.tr("已刷新 ColorOS Hook 运行态与配置", "Refreshed ColorOS Hook status and settings", context.appContext),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showNotice(
                    ColorOsL10n.tr(
                        "读取状态失败：${error.message ?: error.javaClass.simpleName}",
                        "Failed to read status: ${error.message ?: error.javaClass.simpleName}",
                        context.appContext,
                    ),
                    isError = true,
                )
            } finally {
                busy = false
            }
        }
    }

    fun writeSetting(key: String, value: String, label: String, next: (ColorOsSuiteSettings) -> ColorOsSuiteSettings) {
        if (busy) return
        busy = true
        notice = null
        scope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    context.terminal.exec(
                        ColorOsSuiteConfig.buildSecurePutCommand(key, value) + " && " +
                            ColorOsSuiteConfig.buildSecureGetCommand(key),
                        mode = TerminalMode.ROOT,
                        timeoutMs = 10_000L,
                    )
                }
                if (res.isSuccess && res.stdout.trim() == value) {
                    settings = next(settings)
                    showNotice(
                        ColorOsL10n.tr(
                            "已保存「$label」，下次触发即时生效",
                            "Saved \"$label\" — takes effect on next trigger",
                            context.appContext,
                        ),
                    )
                } else if (res.isSuccess) {
                    showNotice(
                        ColorOsL10n.tr(
                            "「$label」回读不一致，请刷新确认",
                            "\"$label\" readback mismatch. Refresh to verify",
                            context.appContext,
                        ),
                        isError = true,
                    )
                } else {
                    showNotice(
                        ColorOsL10n.tr(
                            "写入失败（请确认已授权 Root）：${res.stderr.ifBlank { res.error ?: "exit ${res.exitCode}" }}",
                            "Write failed (check Root access): ${res.stderr.ifBlank { res.error ?: "exit ${res.exitCode}" }}",
                            context.appContext,
                        ),
                        isError = true,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showNotice(
                    ColorOsL10n.tr(
                        "写入异常：${error.message ?: error.javaClass.simpleName}",
                        "Write error: ${error.message ?: error.javaClass.simpleName}",
                        context.appContext,
                    ),
                    isError = true,
                )
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshAll(showFeedback = false)
    }

    Crossfade(targetState = route, label = "coloros_route") { current ->
        when (current) {
            ColorOsRoute.HOME -> HomeDashboardPage(
                settings = settings,
                thetaPowerActive = thetaPowerActive,
                slotStatuses = slotStatuses,
                busy = busy,
                notice = notice,
                noticeError = noticeError,
                onRefresh = { refreshAll(showFeedback = true) },
                onNavigate = { notice = null; route = it },
            )
            ColorOsRoute.WAKEUP -> WakeupSubPage(
                settings = settings,
                thetaPowerActive = thetaPowerActive,
                busy = busy,
                notice = notice,
                noticeError = noticeError,
                onBack = { route = ColorOsRoute.HOME },
                onSetPower = { enabled ->
                    writeSetting(
                        ColorOsSuiteConfig.KEY_POWER_MODE,
                        if (enabled) "1" else "0",
                        ColorOsL10n.tr("电源键长按", "Power key long-press", context.appContext),
                    ) {
                        it.copy(powerEnabled = enabled)
                    }
                },
                onSetBreeno = { enabled ->
                    writeSetting(
                        ColorOsSuiteConfig.KEY_BREENO_MODE,
                        if (enabled) "1" else "0",
                        ColorOsL10n.tr("小布语音唤醒", "Breeno voice wake", context.appContext),
                    ) {
                        it.copy(breenoEnabled = enabled)
                    }
                },
                onSetDirect = { enabled ->
                    writeSetting(
                        ColorOsSuiteConfig.KEY_DIRECT_MODE,
                        if (enabled) "1" else "0",
                        ColorOsL10n.tr("小布识屏与直达", "Breeno Direct capture", context.appContext),
                    ) {
                        it.copy(directEnabled = enabled)
                    }
                },
                onSetCircleSearch = { enabled ->
                    writeSetting(
                        ColorOsSuiteConfig.KEY_CIRCLE_SEARCH,
                        if (enabled) "1" else "0",
                        ColorOsL10n.tr("Google 一圈即搜", "Google Circle to Search", context.appContext),
                    ) {
                        it.copy(circleSearch = enabled)
                    }
                },
                onSetSysuiNav = { enabled ->
                    writeSetting(
                        ColorOsSuiteConfig.KEY_SYSUI_NAV_MODE,
                        if (enabled) "1" else "0",
                        ColorOsL10n.tr("导航栏手势唤醒", "Navigation bar wake", context.appContext),
                    ) {
                        it.copy(sysuiNavEnabled = enabled)
                    }
                },
                onSetSysuiHaptic = { enabled ->
                    writeSetting(
                        ColorOsSuiteConfig.KEY_SYSUI_HAPTIC,
                        if (enabled) "1" else "0",
                        ColorOsL10n.tr("原生马达震动", "Native haptic feedback", context.appContext),
                    ) { it.copy(sysuiHaptic = enabled) }
                },
                onTestWakeup = {
                    val ok = runCatching {
                        val intent = Intent(Intent.ACTION_ASSIST).apply {
                            setPackage(ColorOsSuiteConfig.THETA_PACKAGE)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.appContext.startActivity(intent)
                        true
                    }.getOrDefault(false)
                    showNotice(
                        if (ok) ColorOsL10n.tr("已发送 Theta 快捷唤醒 Intent", "Sent Theta quick-wake Intent", context.appContext)
                        else ColorOsL10n.tr("拉起 Theta 快捷入口失败", "Failed to launch Theta quick wake", context.appContext),
                        isError = !ok,
                    )
                },
            )
            ColorOsRoute.SYSTEM_GUARDS -> SystemGuardsSubPage(
                settings = settings,
                busy = busy,
                notice = notice,
                noticeError = noticeError,
                onBack = { route = ColorOsRoute.HOME },
                onSetVirtualDisplayPatch = { enabled ->
                    writeSetting(
                        ColorOsSuiteConfig.KEY_VDISPLAY_PATCH,
                        if (enabled) "1" else "0",
                        ColorOsL10n.tr("后台虚拟屏兼容补丁", "Background virtual display patch", context.appContext),
                    ) {
                        it.copy(virtualDisplayPatchEnabled = enabled)
                    }
                },
            )
            ColorOsRoute.AI_MEMORY -> AiMemorySubPage(
                context = context,
                settings = settings,
                busy = busy,
                notice = notice,
                noticeError = noticeError,
                probeResult = memoryProbeResult,
                probeOk = memoryProbeOk,
                onBack = { route = ColorOsRoute.HOME },
                onSetEnabled = { enabled ->
                    writeSetting(
                        ColorOsSuiteConfig.KEY_AIMEMORY_ENABLED,
                        if (enabled) "1" else "0",
                        ColorOsL10n.tr("ColorOS 闪记记忆库", "ColorOS AI Memory", context.appContext),
                    ) {
                        it.copy(aiMemoryEnabled = enabled)
                    }
                },
                onProbe = {
                    if (busy) return@AiMemorySubPage
                    busy = true
                    memoryProbeResult = null
                    scope.launch {
                        try {
                            val res = memoryClient.query(ColorOsMemoryQueryEngine.OP_RECENT_MEMORIES, JSONObject().put("limit", 3))
                            res.fold(
                                onSuccess = { obj ->
                                    val ok = obj["ok"]?.jsonPrimitive?.content == "true"
                                    memoryProbeOk = ok
                                    memoryProbeResult = if (!ok) {
                                        ColorOsL10n.tr(
                                            "查询返回错误：${obj["error"]?.jsonPrimitive?.content ?: "unknown"}",
                                            "Query error: ${obj["error"]?.jsonPrimitive?.content ?: "unknown"}",
                                            context.appContext,
                                        )
                                    } else {
                                        val arr = obj["memories"]?.jsonArray
                                        ColorOsL10n.tr(
                                            "连接成功，最近读取到 ${arr?.size ?: 0} 条 ColorOS 闪记记录。",
                                            "Connected. Read ${arr?.size ?: 0} recent ColorOS AI Memory entries.",
                                            context.appContext,
                                        )
                                    }
                                },
                                onFailure = {
                                    memoryProbeOk = false
                                    memoryProbeResult = ColorOsL10n.tr(
                                        "连接失败，请核对闪记作用域，升级插件后重启闪记进程。",
                                        "Connection failed. Verify the AI Memory scope and restart the AI Memory app after upgrading.",
                                        context.appContext,
                                    )
                                },
                            )
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            memoryProbeOk = false
                            memoryProbeResult = ColorOsL10n.tr(
                                "闪记探测失败：${error.javaClass.simpleName}",
                                "AI Memory probe failed: ${error.javaClass.simpleName}",
                                context.appContext,
                            )
                        } finally {
                            busy = false
                        }
                    }
                },
            )
            ColorOsRoute.DIAGNOSTICS -> DiagnosticsSubPage(
                slotStatuses = slotStatuses,
                busy = busy,
                notice = notice,
                noticeError = noticeError,
                onBack = { route = ColorOsRoute.HOME },
                onRefresh = { refreshAll(showFeedback = true) },
                onCopyLogs = { targetName, logs ->
                    copyText(ColorOsL10n.tr("$targetName 日志", "$targetName logs", context.appContext), logs)
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomeDashboardPage(
    settings: ColorOsSuiteSettings,
    thetaPowerActive: Boolean,
    slotStatuses: Map<String, HookSlotStatus>,
    busy: Boolean,
    notice: String?,
    noticeError: Boolean,
    onRefresh: () -> Unit,
    onNavigate: (ColorOsRoute) -> Unit,
) {
    val tokens = ThetaUi.tokens
    val isZh = ColorOsL10n.isChineseUi()
    val total = ColorOsSuiteConfig.ALL_TARGETS.size
    val activeCount = ColorOsSuiteConfig.ALL_TARGETS.count { slotStatuses[it]?.state == HookRuntimeState.ACTIVE }
    val enabledWakeups = listOf(
        settings.powerEnabled && !thetaPowerActive,
        settings.breenoEnabled,
        settings.directEnabled,
        settings.sysuiNavEnabled || settings.circleSearch,
    ).count { it }

    ThetaSettingsPage(
        title = colorOsUiTr("ColorOS 深度集成套件", "ColorOS Deep Integration Suite"),
    ) {
        if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
        notice?.let { FeedbackStrip(it, isError = noticeError) }
        if (thetaPowerActive) {
            FeedbackStrip(
                colorOsUiTr(
                    "检测到 Theta Power 已接管电源键唤醒，本套件电源键 Hook 已自动让位。",
                    "Theta Power is managing power-key wake; this suite's power-key hook automatically yields.",
                ),
                isError = false,
            )
        }

        // Hero status card
        ThetaCard {
            Column(
                Modifier.fillMaxWidth().padding(tokens.pageInset),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        ThetaText(
                            text = when {
                                activeCount == total -> colorOsUiTr("全部作用域已激活", "All scopes active")
                                activeCount > 0 -> colorOsUiTr("部分作用域运行中", "Some scopes active")
                                else -> colorOsUiTr("尚未激活作用域", "No active scopes")
                            },
                            role = ThetaTextRole.TITLE_LARGE,
                            fontWeight = FontWeight.SemiBold,
                        )
                        ThetaText(
                            text = if (isZh) "已就绪 $activeCount / $total 个 LSPosed 槽位"
                            else "$activeCount / $total LSPosed slots ready",
                            role = ThetaTextRole.BODY_SMALL,
                            color = tokens.onSurfaceVariant,
                        )
                    }
                    ThetaStatusBadge(
                        label = if (isZh) "$activeCount/$total 在线" else "$activeCount/$total active",
                        positive = activeCount > 0,
                    )
                }

                // Clean compact dot chips for the 5 scopes
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ColorOsSuiteConfig.ALL_TARGETS.forEach { target ->
                        val st = slotStatuses[target]?.state ?: HookRuntimeState.UNKNOWN
                        ScopeStatusPill(
                            label = targetShortName(target, isZh),
                            active = st == HookRuntimeState.ACTIVE,
                            error = st in setOf(HookRuntimeState.ERROR, HookRuntimeState.CIRCUIT_OPEN, HookRuntimeState.QUARANTINED),
                        )
                    }
                }

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ThetaTonalButton(
                        onClick = onRefresh,
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                    ) {
                        ThetaText(colorOsUiTr("刷新运行态", "Refresh status"), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    ThetaSecondaryButton(
                        onClick = { onNavigate(ColorOsRoute.DIAGNOSTICS) },
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                    ) {
                        ThetaText(colorOsUiTr("作用域诊断", "Diagnostics"), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        ThetaSectionTitle(colorOsUiTr("功能模块", "Modules"))
        ThetaCard {
            ThetaLinkRow(
                title = colorOsUiTr("唤醒与快捷手势", "Wakeup & gestures"),
                summary = colorOsUiTr("电源键、小布语音、识屏直达与导航栏手势", "Power key, Breeno voice, Direct capture & navigation bar"),
                trailingContent = {
                    ValueTrailing(
                        if (isZh) "$enabledWakeups / 4 开启" else "$enabledWakeups / 4 on",
                        if (enabledWakeups > 0) tokens.primary else tokens.onSurfaceVariant,
                    )
                },
                onClick = { onNavigate(ColorOsRoute.WAKEUP) },
            )
            ThetaDivider()
            ThetaLinkRow(
                title = colorOsUiTr("后台虚拟屏兼容补丁", "Virtual display patch"),
                summary = colorOsUiTr("保留后台任务触控与内容隔离标志", "Preserves background task touch & content isolation flags"),
                trailingContent = {
                    ValueTrailing(
                        flagLabel(settings.virtualDisplayPatchEnabled, isZh),
                        if (settings.virtualDisplayPatchEnabled) tokens.primary else tokens.onSurfaceVariant,
                    )
                },
                onClick = { onNavigate(ColorOsRoute.SYSTEM_GUARDS) },
            )
            ThetaDivider()
            ThetaLinkRow(
                title = colorOsUiTr("闪记与个人资料", "AI Memory & personal"),
                summary = colorOsUiTr("小布闪记、便签、账单与行程", "ColorOS AI Memory, notes, bills & trips"),
                trailingContent = {
                    ValueTrailing(
                        if (isZh) "闪记${flagLabel(settings.aiMemoryEnabled, true)}" else flagLabel(settings.aiMemoryEnabled, false),
                        if (settings.aiMemoryEnabled) tokens.primary else tokens.onSurfaceVariant,
                    )
                },
                onClick = { onNavigate(ColorOsRoute.AI_MEMORY) },
            )
            ThetaDivider()
            ThetaLinkRow(
                title = colorOsUiTr("LSPosed 作用域与实时日志", "LSPosed scopes & logs"),
                summary = colorOsUiTr("逐槽位查看运行版本、进程 PID 与错误日志", "Inspect loaded version, PID & error logs per scope"),
                onClick = { onNavigate(ColorOsRoute.DIAGNOSTICS) },
            )
        }

        ThetaHintText(
            colorOsUiTr(
                "首次使用请在插件详情页发布内嵌 Hook，并在 LSPosed 勾选所需作用域（系统框架、系统界面、小布助手、小布识屏、小布记忆）后重启；功能开关热生效无需重启。",
                "First time: publish the embedded hook from the plugin detail page, enable the scopes in LSPosed (System Framework, SystemUI, Breeno, Color Direct, AI Memory), and reboot. Feature switches apply live.",
            ),
        )
    }
}

@Composable
private fun WakeupSubPage(
    settings: ColorOsSuiteSettings,
    thetaPowerActive: Boolean,
    busy: Boolean,
    notice: String?,
    noticeError: Boolean,
    onBack: () -> Unit,
    onSetPower: (Boolean) -> Unit,
    onSetBreeno: (Boolean) -> Unit,
    onSetDirect: (Boolean) -> Unit,
    onSetSysuiNav: (Boolean) -> Unit,
    onSetCircleSearch: (Boolean) -> Unit,
    onSetSysuiHaptic: (Boolean) -> Unit,
    onTestWakeup: () -> Unit,
) {
    val view = LocalView.current
    ThetaSettingsPage(title = colorOsUiTr("唤醒与快捷手势", "Wakeup & gestures"), onBack = onBack) {
        if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
        notice?.let { FeedbackStrip(it, isError = noticeError) }
        if (thetaPowerActive) {
            FeedbackStrip(
                colorOsUiTr(
                    "Theta Power 已接管电源键唤醒，本插件电源键开关已自动禁用让位。",
                    "Theta Power is handling power-key wake; this toggle is disabled automatically.",
                ),
                isError = false,
            )
        }

        ThetaSectionTitle(colorOsUiTr("触发源", "Triggers"))
        ThetaCard {
            ThetaSwitchRow(
                title = colorOsUiTr("电源键长按唤醒", "Power key long-press"),
                subtitle = if (thetaPowerActive) {
                    colorOsUiTr("已被 Theta Power 插件接管，自动让位避免重复唤醒", "Yielding to Theta Power plugin to avoid duplicate wakeups")
                } else {
                    colorOsUiTr(
                        "长按电源键唤起 Theta，目标页由 Theta 内置「助手唤醒」决定",
                        "Long-press power key to wake Theta; destination follows Theta Assistant Wake settings",
                    )
                },
                checked = settings.powerEnabled,
                onCheckedChange = onSetPower,
                enabled = !busy && !thetaPowerActive,
            )
            ThetaDivider()
            ThetaSwitchRow(
                title = colorOsUiTr("小布语音与耳机唤醒", "Breeno voice & headset wake"),
                subtitle = colorOsUiTr("拦截小布语音触发并交给 Theta，保留识别到的语音文本", "Redirects Breeno voice trigger to Theta while keeping recognized text"),
                checked = settings.breenoEnabled,
                onCheckedChange = onSetBreeno,
                enabled = !busy,
            )
            ThetaDivider()
            ThetaSwitchRow(
                title = colorOsUiTr("ColorOS 识屏与直达", "ColorOS Direct capture"),
                subtitle = colorOsUiTr("拦截小布识屏触发并附带屏幕识别文本传给 Theta", "Redirects Color Direct capture and forwards recognized screen text to Theta"),
                checked = settings.directEnabled,
                onCheckedChange = onSetDirect,
                enabled = !busy,
            )
            ThetaDivider()
            ThetaSwitchRow(
                title = colorOsUiTr("导航栏手势唤醒", "Navigation bar gesture wake"),
                subtitle = if (settings.circleSearch) {
                    colorOsUiTr("底角助手手势唤起 Theta，长按导航条交给 Google", "Corner gesture wakes Theta; nav-bar long-press triggers Google")
                } else {
                    colorOsUiTr("接管导航条长按识屏及底角助手手势唤起 Theta", "Redirects nav-bar long-press and corner assistant gesture to Theta")
                },
                checked = settings.sysuiNavEnabled,
                onCheckedChange = onSetSysuiNav,
                enabled = !busy,
            )
            ThetaDivider()
            ThetaSwitchRow(
                title = colorOsUiTr("长按导航条使用 Google 一圈即搜", "Google Circle to Search on nav long-press"),
                subtitle = colorOsUiTr(
                    "系统可能将屏幕内容提供给 Google。需要 Google 应用和系统识屏服务，不可用时保留原操作。",
                    "The system may send screen contents to Google. Requires Google app and system screen search; falls back when unavailable.",
                ),
                checked = settings.circleSearch,
                onCheckedChange = onSetCircleSearch,
                enabled = !busy,
            )
        }

        ThetaSectionTitle(colorOsUiTr("触感反馈", "Haptics"))
        ThetaCard {
            ThetaSwitchRow(
                title = colorOsUiTr("导航栏手势启用原生震动", "Native haptic feedback on nav gesture"),
                subtitle = colorOsUiTr("唤醒成功后轻震反馈，跟随系统触感总开关", "Gentle vibration on wake; follows system haptic toggle"),
                checked = settings.sysuiHaptic,
                onCheckedChange = onSetSysuiHaptic,
                enabled = !busy && settings.sysuiNavEnabled,
            )
        }

        ThetaSectionTitle(colorOsUiTr("快速自检", "Quick check"))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ThetaPrimaryButton(
                onClick = onTestWakeup,
                enabled = !busy,
                modifier = Modifier.weight(1f),
            ) {
                ThetaText(colorOsUiTr("测试唤醒入口", "Test wake"), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            ThetaSecondaryButton(
                onClick = {
                    view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                },
                enabled = !busy,
                modifier = Modifier.weight(1f),
            ) {
                ThetaText(colorOsUiTr("测试长按触感", "Test haptic"), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        ThetaHintText(
            colorOsUiTr(
                "唤醒后的目标界面（快捷问答 / 完整聊天）与自动语音听写统一在 Theta「设置 → 语音与朗读 → 助手唤醒」中配置。",
                "Wake destination (Quick Ask / Full Chat) and auto-voice are configured in Theta Settings → Voice → Assistant Wake.",
            ),
        )
    }
}

@Composable
private fun SystemGuardsSubPage(
    settings: ColorOsSuiteSettings,
    busy: Boolean,
    notice: String?,
    noticeError: Boolean,
    onBack: () -> Unit,
    onSetVirtualDisplayPatch: (Boolean) -> Unit,
) {
    ThetaSettingsPage(title = colorOsUiTr("后台虚拟屏兼容补丁", "Virtual display patch"), onBack = onBack) {
        if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
        notice?.let { FeedbackStrip(it, isError = noticeError) }
        ThetaSectionTitle(colorOsUiTr("系统框架补丁", "System framework patch"))
        ThetaCard {
            ThetaSwitchRow(
                title = colorOsUiTr("启用后台虚拟屏兼容补丁", "Enable background virtual display patch"),
                subtitle = colorOsUiTr(
                    "为 Theta 后台虚拟屏补齐触控与内容隔离标志，避免被 ColorOS 后台策略拦截",
                    "Restores touch and content-isolation flags on Theta's background virtual display under ColorOS policies",
                ),
                checked = settings.virtualDisplayPatchEnabled,
                onCheckedChange = onSetVirtualDisplayPatch,
                enabled = !busy,
            )
        }
        ThetaHintText(
            colorOsUiTr(
                "无障碍自动保持已内置到 Theta「设置 → 设备权限 → 屏幕控制与 Root」，本套件不再重复守护。",
                "Accessibility keep-alive is built into Theta Settings → Device permissions → Screen control & Root.",
            ),
        )
        ThetaHintText(
            colorOsUiTr(
                "首次开启需确认 LSPosed 已勾选「系统框架」并重启系统生效。",
                "First time: enable System Framework in LSPosed and reboot.",
            ),
        )
    }
}

@Composable
private fun AiMemorySubPage(
    context: PluginContext,
    settings: ColorOsSuiteSettings,
    busy: Boolean,
    notice: String?,
    noticeError: Boolean,
    probeResult: String?,
    probeOk: Boolean,
    onBack: () -> Unit,
    onSetEnabled: (Boolean) -> Unit,
    onProbe: () -> Unit,
) {
    ThetaSettingsPage(title = colorOsUiTr("闪记与个人资料", "AI Memory & personal"), onBack = onBack) {
        if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
        notice?.let { FeedbackStrip(it, isError = noticeError) }

        ThetaSectionTitle(colorOsUiTr("只读桥接", "Read-only bridge"))
        ThetaCard {
            ThetaSwitchRow(
                title = colorOsUiTr("启用小布记忆只读检索", "Enable ColorOS AI Memory read-only access"),
                subtitle = colorOsUiTr(
                    "允许 Theta 通过 coloros_memory_search / coloros_memory_get 检索闪记笔记、截图 OCR 与收藏地点",
                    "Allows Theta to query notes, screenshot OCR & saved places via coloros_memory_search / coloros_memory_get",
                ),
                checked = settings.aiMemoryEnabled,
                onCheckedChange = onSetEnabled,
                enabled = !busy,
            )
        }

        ThetaTonalButton(
            onClick = onProbe,
            enabled = !busy && settings.aiMemoryEnabled,
            modifier = Modifier.fillMaxWidth(),
        ) {
            ThetaText(colorOsUiTr("测试读取最近 3 条闪记记录", "Test reading 3 recent memories"))
        }

        probeResult?.let { msg ->
            FeedbackStrip(msg, isError = !probeOk)
        }

        PersonalAccessRows(context)
        ThetaHintText(
            colorOsUiTr(
                "安全边界：小布记忆内的 DataShareProvider 桥接仅放行 Root 与 Theta 自身 UID，所有 SQL 查询严格只读并限制返回大小。",
                "Security boundary: the DataShareProvider bridge allows only Root and Theta's UID; all SQL queries are read-only and size-bounded.",
            ),
        )
    }
}

@Composable
private fun DiagnosticsSubPage(
    slotStatuses: Map<String, HookSlotStatus>,
    busy: Boolean,
    notice: String?,
    noticeError: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onCopyLogs: (String, String) -> Unit,
) {
    val tokens = ThetaUi.tokens
    val isZh = ColorOsL10n.isChineseUi()
    var expandedTargets by remember { mutableStateOf<Set<String>>(emptySet()) }

    ThetaSettingsPage(title = colorOsUiTr("作用域诊断与日志", "Scope diagnostics & logs"), onBack = onBack) {
        if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
        notice?.let { FeedbackStrip(it, isError = noticeError) }

        ThetaPrimaryButton(
            onClick = onRefresh,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            ThetaText(
                if (isZh) "刷新全部 ${ColorOsSuiteConfig.ALL_TARGETS.size} 个槽位状态"
                else "Refresh all ${ColorOsSuiteConfig.ALL_TARGETS.size} slots",
            )
        }

        ThetaSectionTitle(colorOsUiTr("作用域运行态", "Scope runtime status"))
        ColorOsSuiteConfig.ALL_TARGETS.forEach { target ->
            val slot = slotStatuses[target]
            val st = slot?.state ?: HookRuntimeState.NOT_PUBLISHED
            val logs = slot?.diagnosticLogs.orEmpty()
            val hasError = !slot?.lastError.isNullOrBlank()
            val showLogs = target in expandedTargets || hasError
            val shortName = targetShortName(target, isZh)

            ThetaCard {
                Column(
                    Modifier.fillMaxWidth().padding(tokens.pageInset),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            ThetaText(shortName, role = ThetaTextRole.TITLE_SMALL, fontWeight = FontWeight.SemiBold)
                            ThetaText(
                                text = target,
                                role = ThetaTextRole.LABEL_SMALL,
                                color = tokens.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        ThetaStatusBadge(
                            label = stateShortLabel(st, isZh),
                            positive = st == HookRuntimeState.ACTIVE,
                        )
                    }

                    ThetaText(
                        text = buildString {
                            if (slot != null) {
                                append(if (isZh) "发布 v${slot.publishedVersionCode} · 运行 " else "Published v${slot.publishedVersionCode} · Loaded ")
                                append(slot.loadedVersionCode?.let { "v$it" } ?: if (isZh) "未加载" else "none")
                                slot.processName?.takeIf { it.isNotBlank() }?.let { append(" · PID ${slot.pid}") }
                            } else {
                                append(if (isZh) "尚未发布到宿主 Hook 槽位" else "Not published to host hook slot")
                            }
                        },
                        role = ThetaTextRole.BODY_SMALL,
                        color = tokens.onSurfaceVariant,
                    )

                    slot?.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                        FeedbackStrip(err, isError = true)
                    }

                    if (logs.isNotEmpty()) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ThetaSecondaryButton(
                                onClick = {
                                    expandedTargets = if (target in expandedTargets) expandedTargets - target else expandedTargets + target
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                ThetaText(
                                    if (showLogs) colorOsUiTr("收起日志", "Hide logs")
                                    else (if (isZh) "查看日志 (${logs.size})" else "View logs (${logs.size})"),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (showLogs) {
                                ThetaTonalButton(
                                    onClick = { onCopyLogs(shortName, logs.joinToString("\n")) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    ThetaText(colorOsUiTr("复制日志", "Copy logs"), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                        if (showLogs) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(tokens.surfaceContainer)
                                    .padding(10.dp),
                            ) {
                                androidx.compose.material3.Text(
                                    text = logs.takeLast(12).joinToString("\n"),
                                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                    ),
                                    color = tokens.onSurface,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScopeStatusPill(label: String, active: Boolean, error: Boolean) {
    val tokens = ThetaUi.tokens
    val dotColor = when {
        error -> tokens.error
        active -> tokens.primary
        else -> tokens.onSurfaceVariant.copy(alpha = 0.45f)
    }
    val bgColor = when {
        error -> tokens.errorContainer.copy(alpha = 0.7f)
        active -> tokens.primaryContainer.copy(alpha = 0.65f)
        else -> tokens.surfaceContainerHigh
    }
    val textColor = when {
        error -> tokens.onErrorContainer
        active -> tokens.onPrimaryContainer
        else -> tokens.onSurfaceVariant
    }
    Row(
        modifier = Modifier
            .clip(tokens.statusShape)
            .background(bgColor)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(Modifier.size(6.dp).background(dotColor, CircleShape))
        ThetaText(
            text = label,
            role = ThetaTextRole.LABEL_SMALL,
            fontWeight = FontWeight.Medium,
            color = textColor,
            maxLines = 1,
        )
    }
}

@Composable
private fun FeedbackStrip(message: String, isError: Boolean) {
    val tokens = ThetaUi.tokens
    val bg = if (isError) tokens.errorContainer else tokens.primaryContainer
    val fg = if (isError) tokens.onErrorContainer else tokens.onPrimaryContainer
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(tokens.cardShape)
            .background(bg)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(7.dp).background(if (isError) tokens.error else tokens.primary, CircleShape))
        ThetaText(
            text = message,
            role = ThetaTextRole.BODY_SMALL,
            color = fg,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ValueTrailing(text: String, color: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ThetaText(
            text = text,
            role = ThetaTextRole.LABEL_MEDIUM,
            color = color,
            maxLines = 1,
        )
        ThetaText(
            text = "›",
            role = ThetaTextRole.TITLE_MEDIUM,
            color = ThetaUi.tokens.onSurfaceVariant.copy(alpha = 0.6f),
        )
    }
}

private fun flagLabel(on: Boolean, isZh: Boolean): String = when {
    isZh && on -> "已开启"
    isZh -> "已关闭"
    on -> "On"
    else -> "Off"
}

private fun targetShortName(target: String, isZh: Boolean): String = when (target) {
    ColorOsSuiteConfig.TARGET_SYSTEM -> if (isZh) "系统框架" else "System"
    ColorOsSuiteConfig.TARGET_SYSTEMUI -> if (isZh) "系统界面" else "SystemUI"
    ColorOsSuiteConfig.TARGET_BREENO -> if (isZh) "小布助手" else "Breeno"
    ColorOsSuiteConfig.TARGET_COLOR_DIRECT -> if (isZh) "小布识屏" else "Direct"
    ColorOsSuiteConfig.TARGET_AI_MEMORY -> if (isZh) "小布记忆" else "AI Memory"
    else -> target
}

private fun stateShortLabel(state: HookRuntimeState, isZh: Boolean): String = when (state) {
    HookRuntimeState.ACTIVE -> if (isZh) "已激活" else "Active"
    HookRuntimeState.PENDING_RESTART -> if (isZh) "待重启" else "Reboot"
    HookRuntimeState.SCOPE_MISSING -> if (isZh) "缺作用域" else "No scope"
    HookRuntimeState.DISABLED -> if (isZh) "已停用" else "Disabled"
    HookRuntimeState.NOT_PUBLISHED -> if (isZh) "未发布" else "Unpublished"
    HookRuntimeState.CIRCUIT_OPEN -> if (isZh) "已熔断" else "Tripped"
    HookRuntimeState.QUARANTINED -> if (isZh) "已隔离" else "Quarantined"
    HookRuntimeState.ERROR -> if (isZh) "异常" else "Error"
    HookRuntimeState.UNKNOWN -> if (isZh) "未知" else "Unknown"
}

@Composable
private fun personalAccessLabel(key: PersonalAccess): String = when (key) {
    PersonalAccess.NOTES -> colorOsUiTr(key.label, "Read system notes")
    PersonalAccess.NOTES_WRITE -> colorOsUiTr(key.label, "Create & trash notes")
    PersonalAccess.ALARMS -> colorOsUiTr(key.label, "Read system alarms")
    PersonalAccess.ALARMS_WRITE -> colorOsUiTr(key.label, "Edit & delete alarms")
    PersonalAccess.BILLS -> colorOsUiTr(key.label, "Bills & spending")
    PersonalAccess.FLIGHTS -> colorOsUiTr(key.label, "Flights")
    PersonalAccess.TRAINS -> colorOsUiTr(key.label, "Trains")
    PersonalAccess.HOTELS -> colorOsUiTr(key.label, "Hotel bookings")
    PersonalAccess.TODOS -> colorOsUiTr(key.label, "To-dos")
    PersonalAccess.CALENDAR_TODOS -> colorOsUiTr(key.label, "Calendar tasks")
    PersonalAccess.DAILY_EVENTS -> colorOsUiTr(key.label, "Daily events")
    PersonalAccess.COLLECTIONS -> colorOsUiTr(key.label, "Memory collections")
    PersonalAccess.RECORDINGS -> colorOsUiTr(key.label, "Recording index")
    PersonalAccess.FILES -> colorOsUiTr(key.label, "Local file index")
    PersonalAccess.APP_FILES -> colorOsUiTr(key.label, "App file index")
    PersonalAccess.PHOTOS -> colorOsUiTr(key.label, "Photo and screenshot index")
}

@Composable
private fun personalAccessHint(key: PersonalAccess): String = when (key) {
    PersonalAccess.NOTES -> colorOsUiTr(key.hint, "Search titles and bodies excluding trash. Requires Notes access.")
    PersonalAccess.NOTES_WRITE -> colorOsUiTr(key.hint, "Each write requires chat confirmation. Permanent delete is disabled.")
    PersonalAccess.ALARMS -> colorOsUiTr(key.hint, "View time, label, repeat rules and enabled state. Requires Clock access.")
    PersonalAccess.ALARMS_WRITE -> colorOsUiTr(key.hint, "Change time, toggle, or delete a single alarm. Always confirmed; delete is irreversible.")
    PersonalAccess.BILLS -> colorOsUiTr(key.hint, "Read system-recorded transactions. Sums raw amounts without refund inference.")
    PersonalAccess.FLIGHTS -> colorOsUiTr(key.hint, "Scheduled times, flight numbers, and airports")
    PersonalAccess.TRAINS -> colorOsUiTr(key.hint, "Scheduled departure/arrival, train numbers, and stations")
    PersonalAccess.HOTELS -> colorOsUiTr(key.hint, "Hotel name, address, check-in and check-out times")
    PersonalAccess.TODOS -> colorOsUiTr(key.hint, "Task names, due times, and sources")
    PersonalAccess.CALENDAR_TODOS -> colorOsUiTr(key.hint, "Planned times and source app. A planned end does not imply completion.")
    PersonalAccess.DAILY_EVENTS -> colorOsUiTr(key.hint, "System-inferred activities and times may be inaccurate.")
    PersonalAccess.COLLECTIONS -> colorOsUiTr(key.hint, "Names and summaries filtered by indexing time.")
    PersonalAccess.RECORDINGS -> colorOsUiTr(key.hint, "Names, duration and transcript availability. No audio or transcript text.")
    PersonalAccess.FILES -> colorOsUiTr(key.hint, "Names, titles and sizes. No paths or file contents.")
    PersonalAccess.APP_FILES -> colorOsUiTr(key.hint, "Names, source apps and sizes. Files stay closed.")
    PersonalAccess.PHOTOS -> colorOsUiTr(key.hint, "Albums, tags and captions. Original images stay closed.")
}

@Composable
private fun PersonalAccessRows(context: PluginContext) {
    val access = remember(context) { AccessStore(context.prefs) }
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf<Set<PersonalAccess>>(emptySet()) }
    var pending by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    suspend fun refresh(change: Pair<PersonalAccess, Boolean>? = null) {
        try {
            enabled = withContext(Dispatchers.IO) {
                if (change != null) access.toggle(change.first, change.second)
                PersonalAccess.entries.filterTo(mutableSetOf(), access::allowed)
            }
            failed = false
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { failed = true }
        finally { pending = false }
    }
    LaunchedEffect(access) { refresh() }

    ThetaSectionTitle(colorOsUiTr("个人资料", "Personal data"))
    ThetaHintText(
        colorOsUiTr(
            "默认全部关闭。查询内容会进入会话并可能发送给当前模型。关闭开关不会删除已有对话。",
            "All disabled by default. Retrieved content enters the chat and may be sent to your active model. Turning a toggle off does not delete past chats.",
        ),
    )
    if (failed) FeedbackStrip(colorOsUiTr("读取或保存授权失败，请返回后重试。", "Failed to load or save access settings. Go back and try again."), isError = true)
    PersonalAccess.entries.forEach { key ->
        if (key == PersonalAccess.BILLS) {
            ThetaSectionTitle(colorOsUiTr("系统数据索引 · DMP", "System data index · DMP"))
            ThetaHintText(
                colorOsUiTr(
                    "开启即允许通过 Root 只读查询当前用户的对应索引。需要支持 JSON 的 sqlite3。索引可能延迟或缺失。",
                    "Allows Root read-only queries against this user's index. Requires sqlite3 with JSON support. Data may be delayed or incomplete.",
                ),
            )
        }
        ThetaCard {
            ThetaSwitchRow(
                title = personalAccessLabel(key),
                subtitle = personalAccessHint(key),
                checked = key in enabled,
                enabled = !pending && !failed && (key.requires == null || key.requires in enabled),
                onCheckedChange = { value ->
                    pending = true
                    scope.launch { refresh(key to value) }
                },
            )
        }
    }
}
