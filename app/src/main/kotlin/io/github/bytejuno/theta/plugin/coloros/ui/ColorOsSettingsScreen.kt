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
import io.github.bytejuno.theta.plugin.coloros.ColorOsSuiteConfig
import io.github.bytejuno.theta.plugin.coloros.ColorOsSuiteSettings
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
        showNotice("已复制 $label")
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
                if (showFeedback) showNotice("已刷新 ColorOS Hook 运行态与配置")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showNotice("读取状态失败：${error.message ?: error.javaClass.simpleName}", isError = true)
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
                    showNotice("已保存「$label」，下次触发即时生效")
                } else if (res.isSuccess) {
                    showNotice("「$label」回读不一致，请刷新确认", isError = true)
                } else {
                    showNotice("写入失败（请确认已授权 Root）：${res.stderr.ifBlank { res.error ?: "exit ${res.exitCode}" }}", isError = true)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showNotice("写入异常：${error.message ?: error.javaClass.simpleName}", isError = true)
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
                    writeSetting(ColorOsSuiteConfig.KEY_POWER_MODE, if (enabled) "1" else "0", "电源键长按") {
                        it.copy(powerEnabled = enabled)
                    }
                },
                onSetBreeno = { enabled ->
                    writeSetting(ColorOsSuiteConfig.KEY_BREENO_MODE, if (enabled) "1" else "0", "小布语音唤醒") {
                        it.copy(breenoEnabled = enabled)
                    }
                },
                onSetDirect = { enabled ->
                    writeSetting(ColorOsSuiteConfig.KEY_DIRECT_MODE, if (enabled) "1" else "0", "小布识屏与直达") {
                        it.copy(directEnabled = enabled)
                    }
                },
                onSetCircleSearch = { enabled ->
                    writeSetting(ColorOsSuiteConfig.KEY_CIRCLE_SEARCH, if (enabled) "1" else "0", "Google 一圈即搜") {
                        it.copy(circleSearch = enabled)
                    }
                },
                onSetSysuiNav = { enabled ->
                    writeSetting(ColorOsSuiteConfig.KEY_SYSUI_NAV_MODE, if (enabled) "1" else "0", "导航栏手势唤醒") {
                        it.copy(sysuiNavEnabled = enabled)
                    }
                },
                onSetSysuiHaptic = { enabled ->
                    writeSetting(ColorOsSuiteConfig.KEY_SYSUI_HAPTIC, if (enabled) "1" else "0", "原生马达震动") { it.copy(sysuiHaptic = enabled) }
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
                        if (ok) "已发送 Theta 快捷唤醒 Intent" else "拉起 Theta 快捷入口失败",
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
                    writeSetting(ColorOsSuiteConfig.KEY_VDISPLAY_PATCH, if (enabled) "1" else "0", "后台虚拟屏兼容补丁") {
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
                    writeSetting(ColorOsSuiteConfig.KEY_AIMEMORY_ENABLED, if (enabled) "1" else "0", "ColorOS 闪记记忆库") {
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
                                        "查询返回错误：${obj["error"]?.jsonPrimitive?.content ?: "unknown"}"
                                    } else {
                                        val arr = obj["memories"]?.jsonArray
                                        "连接成功，最近读取到 ${arr?.size ?: 0} 条 ColorOS 闪记记录。"
                                    }
                                },
                                onFailure = {
                                    memoryProbeOk = false
                                    memoryProbeResult = "连接失败，请核对闪记作用域，升级插件后重启闪记进程。"
                                },
                            )
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            memoryProbeOk = false
                            memoryProbeResult = "闪记探测失败：${error.javaClass.simpleName}"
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
                onCopyLogs = { targetName, logs -> copyText("$targetName 日志", logs) },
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
    val total = ColorOsSuiteConfig.ALL_TARGETS.size
    val activeCount = ColorOsSuiteConfig.ALL_TARGETS.count { slotStatuses[it]?.state == HookRuntimeState.ACTIVE }
    val enabledWakeups = listOf(
        settings.powerEnabled && !thetaPowerActive,
        settings.breenoEnabled,
        settings.directEnabled,
        settings.sysuiNavEnabled || settings.circleSearch,
    ).count { it }

    ThetaSettingsPage(
        title = "ColorOS 深度集成套件",
    ) {
        if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
        notice?.let { FeedbackStrip(it, isError = noticeError) }
        if (thetaPowerActive) {
            FeedbackStrip("检测到 Theta Power 已接管电源键唤醒，本套件电源键 Hook 已自动让位。", isError = false)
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
                            text = if (activeCount == total) "全部作用域已激活" else if (activeCount > 0) "部分作用域运行中" else "尚未激活作用域",
                            role = ThetaTextRole.TITLE_LARGE,
                            fontWeight = FontWeight.SemiBold,
                        )
                        ThetaText(
                            text = "已就绪 $activeCount / $total 个 LSPosed 槽位",
                            role = ThetaTextRole.BODY_SMALL,
                            color = tokens.onSurfaceVariant,
                        )
                    }
                    ThetaStatusBadge(
                        label = "$activeCount/$total 在线",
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
                            label = targetShortName(target),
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
                        ThetaText("刷新运行态", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    ThetaSecondaryButton(
                        onClick = { onNavigate(ColorOsRoute.DIAGNOSTICS) },
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                    ) {
                        ThetaText("作用域诊断", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        ThetaSectionTitle("功能模块")
        ThetaCard {
            ThetaLinkRow(
                title = "唤醒与快捷手势",
                summary = "电源键、小布语音、识屏直达与导航栏手势",
                trailingContent = { ValueTrailing("$enabledWakeups / 4 开启", if (enabledWakeups > 0) tokens.primary else tokens.onSurfaceVariant) },
                onClick = { onNavigate(ColorOsRoute.WAKEUP) },
            )
            ThetaDivider()
            ThetaLinkRow(
                title = "后台虚拟屏兼容补丁",
                summary = "保留后台任务触控与内容隔离标志",
                trailingContent = {
                    ValueTrailing(
                        flagLabel(settings.virtualDisplayPatchEnabled),
                        if (settings.virtualDisplayPatchEnabled) tokens.primary else tokens.onSurfaceVariant,
                    )
                },
                onClick = { onNavigate(ColorOsRoute.SYSTEM_GUARDS) },
            )
            ThetaDivider()
            ThetaLinkRow(
                title = "闪记与个人资料",
                summary = "小布闪记、便签、账单与行程",
                trailingContent = {
                    ValueTrailing(
                        "闪记" + flagLabel(settings.aiMemoryEnabled),
                        if (settings.aiMemoryEnabled) tokens.primary else tokens.onSurfaceVariant,
                    )
                },
                onClick = { onNavigate(ColorOsRoute.AI_MEMORY) },
            )
            ThetaDivider()
            ThetaLinkRow(
                title = "LSPosed 作用域与实时日志",
                summary = "逐槽位查看运行版本、进程 PID 与错误日志",
                onClick = { onNavigate(ColorOsRoute.DIAGNOSTICS) },
            )
        }

        ThetaHintText(
            "首次使用请在插件详情页发布内嵌 Hook，并在 LSPosed 勾选所需作用域（系统框架、系统界面、小布助手、小布识屏、小布记忆）后重启；功能开关热生效无需重启。",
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
    ThetaSettingsPage(title = "唤醒与快捷手势", onBack = onBack) {
        if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
        notice?.let { FeedbackStrip(it, isError = noticeError) }
        if (thetaPowerActive) {
            FeedbackStrip("Theta Power 已接管电源键唤醒，本插件电源键开关已自动禁用让位。", isError = false)
        }

        ThetaSectionTitle("触发源")
        ThetaCard {
            ThetaSwitchRow(
                title = "电源键长按唤醒",
                subtitle = if (thetaPowerActive) {
                    "已被 Theta Power 插件接管，自动让位避免重复唤醒"
                } else {
                    "长按电源键唤起 Theta，目标页由 Theta 内置「助手唤醒」决定"
                },
                checked = settings.powerEnabled,
                onCheckedChange = onSetPower,
                enabled = !busy && !thetaPowerActive,
            )
            ThetaDivider()
            ThetaSwitchRow(
                title = "小布语音与耳机唤醒",
                subtitle = "拦截小布语音触发并交给 Theta，保留识别到的语音文本",
                checked = settings.breenoEnabled,
                onCheckedChange = onSetBreeno,
                enabled = !busy,
            )
            ThetaDivider()
            ThetaSwitchRow(
                title = "ColorOS 识屏与直达",
                subtitle = "拦截小布识屏触发并附带屏幕识别文本传给 Theta",
                checked = settings.directEnabled,
                onCheckedChange = onSetDirect,
                enabled = !busy,
            )
            ThetaDivider()
            ThetaSwitchRow(
                title = "导航栏手势唤醒",
                subtitle = if (settings.circleSearch) "底角助手手势唤起 Theta，长按导航条交给 Google"
                    else "接管导航条长按识屏及底角助手手势唤起 Theta",
                checked = settings.sysuiNavEnabled,
                onCheckedChange = onSetSysuiNav,
                enabled = !busy,
            )
            ThetaDivider()
            ThetaSwitchRow(
                title = "长按导航条使用 Google 一圈即搜",
                subtitle = "系统可能将屏幕内容提供给 Google。需要 Google 应用和系统识屏服务，不可用时保留原操作。",
                checked = settings.circleSearch,
                onCheckedChange = onSetCircleSearch,
                enabled = !busy,
            )
        }

        ThetaSectionTitle("触感反馈")
        ThetaCard {
            ThetaSwitchRow(
                title = "导航栏手势启用原生震动",
                subtitle = "唤醒成功后轻震反馈，跟随系统触感总开关",
                checked = settings.sysuiHaptic,
                onCheckedChange = onSetSysuiHaptic,
                enabled = !busy && settings.sysuiNavEnabled,
            )
        }

        ThetaSectionTitle("快速自检")
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ThetaPrimaryButton(
                onClick = onTestWakeup,
                enabled = !busy,
                modifier = Modifier.weight(1f),
            ) {
                ThetaText("测试唤醒入口", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            ThetaSecondaryButton(
                onClick = {
                    view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                },
                enabled = !busy,
                modifier = Modifier.weight(1f),
            ) {
                ThetaText("测试长按触感", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        ThetaHintText("唤醒后的目标界面（快捷问答 / 完整聊天）与自动语音听写统一在 Theta「设置 → 语音与朗读 → 助手唤醒」中配置。")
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
    ThetaSettingsPage(title = "后台虚拟屏兼容补丁", onBack = onBack) {
        if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
        notice?.let { FeedbackStrip(it, isError = noticeError) }
        ThetaSectionTitle("系统框架补丁")
        ThetaCard {
            ThetaSwitchRow(
                title = "启用后台虚拟屏兼容补丁",
                subtitle = "为 Theta 后台虚拟屏补齐触控与内容隔离标志，避免被 ColorOS 后台策略拦截",
                checked = settings.virtualDisplayPatchEnabled,
                onCheckedChange = onSetVirtualDisplayPatch,
                enabled = !busy,
            )
        }
        ThetaHintText("无障碍自动保持已内置到 Theta「设置 → 设备权限 → 屏幕控制与 Root」，本套件不再重复守护。")
        ThetaHintText("首次开启需确认 LSPosed 已勾选「系统框架」并重启系统生效。")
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
    ThetaSettingsPage(title = "闪记与个人资料", onBack = onBack) {
        if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
        notice?.let { FeedbackStrip(it, isError = noticeError) }

        ThetaSectionTitle("只读桥接")
        ThetaCard {
            ThetaSwitchRow(
                title = "启用小布记忆只读检索",
                subtitle = "允许 Theta 通过 coloros_memory_search / coloros_memory_get 检索闪记笔记、截图 OCR 与收藏地点",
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
            ThetaText("测试读取最近 3 条闪记记录")
        }

        probeResult?.let { msg ->
            FeedbackStrip(msg, isError = !probeOk)
        }

        PersonalAccessRows(context)
        ThetaHintText("安全边界：小布记忆内的 DataShareProvider 桥接仅放行 Root 与 Theta 自身 UID，所有 SQL 查询严格只读并限制返回大小。")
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
    var expandedTargets by remember { mutableStateOf<Set<String>>(emptySet()) }

    ThetaSettingsPage(title = "作用域诊断与日志", onBack = onBack) {
        if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
        notice?.let { FeedbackStrip(it, isError = noticeError) }

        ThetaPrimaryButton(
            onClick = onRefresh,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            ThetaText("刷新全部 ${ColorOsSuiteConfig.ALL_TARGETS.size} 个槽位状态")
        }

        ThetaSectionTitle("作用域运行态")
        ColorOsSuiteConfig.ALL_TARGETS.forEach { target ->
            val slot = slotStatuses[target]
            val st = slot?.state ?: HookRuntimeState.NOT_PUBLISHED
            val logs = slot?.diagnosticLogs.orEmpty()
            val hasError = !slot?.lastError.isNullOrBlank()
            val showLogs = target in expandedTargets || hasError
            val shortName = targetShortName(target)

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
                            label = stateShortLabel(st),
                            positive = st == HookRuntimeState.ACTIVE,
                        )
                    }

                    ThetaText(
                        text = buildString {
                            if (slot != null) {
                                append("发布 v${slot.publishedVersionCode} · 运行 ")
                                append(slot.loadedVersionCode?.let { "v$it" } ?: "未加载")
                                slot.processName?.takeIf { it.isNotBlank() }?.let { append(" · PID ${slot.pid}") }
                            } else {
                                append("尚未发布到宿主 Hook 槽位")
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
                                ThetaText(if (showLogs) "收起日志" else "查看日志 (${logs.size})", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (showLogs) {
                                ThetaTonalButton(
                                    onClick = { onCopyLogs(shortName, logs.joinToString("\n")) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    ThetaText("复制日志", maxLines = 1, overflow = TextOverflow.Ellipsis)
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

private fun flagLabel(on: Boolean): String = if (on) "已开启" else "已关闭"

private fun targetShortName(target: String): String = when (target) {
    ColorOsSuiteConfig.TARGET_SYSTEM -> "系统框架"
    ColorOsSuiteConfig.TARGET_SYSTEMUI -> "系统界面"
    ColorOsSuiteConfig.TARGET_BREENO -> "小布助手"
    ColorOsSuiteConfig.TARGET_COLOR_DIRECT -> "小布识屏"
    ColorOsSuiteConfig.TARGET_AI_MEMORY -> "小布记忆"
    else -> target
}

private fun stateShortLabel(state: HookRuntimeState): String = when (state) {
    HookRuntimeState.ACTIVE -> "已激活"
    HookRuntimeState.PENDING_RESTART -> "待重启"
    HookRuntimeState.SCOPE_MISSING -> "缺作用域"
    HookRuntimeState.DISABLED -> "已停用"
    HookRuntimeState.NOT_PUBLISHED -> "未发布"
    HookRuntimeState.CIRCUIT_OPEN -> "已熔断"
    HookRuntimeState.QUARANTINED -> "已隔离"
    HookRuntimeState.ERROR -> "异常"
    HookRuntimeState.UNKNOWN -> "未知"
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

    ThetaSectionTitle("个人资料")
    ThetaHintText("默认全部关闭。查询内容会进入会话并可能发送给当前模型。关闭开关不会删除已有对话。")
    if (failed) FeedbackStrip("读取或保存授权失败，请返回后重试。", isError = true)
    PersonalAccess.entries.forEach { key ->
        if (key == PersonalAccess.BILLS) {
            ThetaSectionTitle("系统数据索引 · DMP")
            ThetaHintText("开启即允许通过 Root 只读查询当前用户的对应索引。需要支持 JSON 的 sqlite3。索引可能延迟或缺失。")
        }
        ThetaCard {
            ThetaSwitchRow(
                title = key.label,
                subtitle = key.hint,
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
