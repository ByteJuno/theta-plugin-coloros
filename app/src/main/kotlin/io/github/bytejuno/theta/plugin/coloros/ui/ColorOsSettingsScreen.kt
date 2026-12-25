package io.github.bytejuno.theta.plugin.coloros.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.theta.plugin.coloros.ColorOsSuiteConfig
import io.github.bytejuno.theta.plugin.coloros.ColorOsSuiteSettings
import io.github.bytejuno.theta.plugin.coloros.WakeupMode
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
import io.github.bytejuno.thetacore.sdk.ui.ThetaRadioRow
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
    var memoryProbeResult by remember { mutableStateOf<String?>(null) }

    suspend fun loadSettingsViaRoot(): ColorOsSuiteSettings = withContext(Dispatchers.IO) {
        val keys = listOf(
            ColorOsSuiteConfig.KEY_POWER_MODE,
            ColorOsSuiteConfig.LEGACY_POWER_MODE,
            ColorOsSuiteConfig.KEY_BREENO_MODE,
            ColorOsSuiteConfig.KEY_DIRECT_MODE,
            ColorOsSuiteConfig.KEY_SYSUI_NAV_MODE,
            ColorOsSuiteConfig.KEY_SYSUI_HAPTIC,
            ColorOsSuiteConfig.KEY_A11Y_GUARD,
            ColorOsSuiteConfig.KEY_VDISPLAY_PATCH,
            ColorOsSuiteConfig.KEY_AIMEMORY_ENABLED,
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
            ColorOsSuiteConfig.readSnapshot { map[it] }
        } else {
            ColorOsSuiteConfig.readFromResolver(context.appContext.contentResolver)
        }
    }

    fun refreshAll(showFeedback: Boolean = false) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                settings = loadSettingsViaRoot()
                val list = withContext(Dispatchers.IO) {
                    runCatching { context.hooks.refresh() }.getOrDefault(emptyList())
                }
                slotStatuses = list.filter { it.id == ColorOsSuiteConfig.PLUGIN_ID || it.target in ColorOsSuiteConfig.ALL_TARGETS }
                    .associateBy { it.target }
                if (showFeedback) notice = "已刷新 ColorOS Hook 运行态与配置。"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                notice = "读取状态失败：${error.message ?: error.javaClass.simpleName}"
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
                        ColorOsSuiteConfig.buildSecurePutCommand(key, value),
                        mode = TerminalMode.ROOT,
                        timeoutMs = 10_000L,
                    )
                }
                if (res.isSuccess) {
                    settings = next(settings)
                    notice = "已更新「$label」配置（热生效，无需重启）。"
                } else {
                    notice = "写入配置失败（请确认已授权 Root）：${res.stderr.ifBlank { res.error ?: "exit ${res.exitCode}" }}"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                notice = "写入配置异常：${error.message ?: error.javaClass.simpleName}"
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshAll(showFeedback = false)
    }

    when (route) {
        ColorOsRoute.HOME -> HomeDashboardPage(
            settings = settings,
            slotStatuses = slotStatuses,
            busy = busy,
            notice = notice,
            onRefresh = { refreshAll(showFeedback = true) },
            onNavigate = { notice = null; route = it },
        )
        ColorOsRoute.WAKEUP -> WakeupSubPage(
            settings = settings,
            busy = busy,
            notice = notice,
            onBack = { route = ColorOsRoute.HOME },
            onSetPower = { mode ->
                writeSetting(ColorOsSuiteConfig.KEY_POWER_MODE, mode.wireValue, "电源键长按") { it.copy(powerMode = mode) }
            },
            onSetBreeno = { mode ->
                writeSetting(ColorOsSuiteConfig.KEY_BREENO_MODE, mode.wireValue, "小布语音唤醒") { it.copy(breenoMode = mode) }
            },
            onSetDirect = { mode ->
                writeSetting(ColorOsSuiteConfig.KEY_DIRECT_MODE, mode.wireValue, "小布识屏/直达") { it.copy(directMode = mode) }
            },
            onSetSysuiNav = { mode ->
                writeSetting(ColorOsSuiteConfig.KEY_SYSUI_NAV_MODE, mode.wireValue, "导航栏手势唤醒") { it.copy(sysuiNavMode = mode) }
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
                notice = if (ok) "已发送 Theta 语音/快捷唤醒 Intent。" else "拉起 Theta 快捷入口失败。"
            },
        )
        ColorOsRoute.SYSTEM_GUARDS -> SystemGuardsSubPage(
            settings = settings,
            busy = busy,
            notice = notice,
            onBack = { route = ColorOsRoute.HOME },
            onSetA11yGuard = { enabled ->
                writeSetting(ColorOsSuiteConfig.KEY_A11Y_GUARD, if (enabled) "1" else "0", "无障碍保活守护") {
                    it.copy(a11yGuardEnabled = enabled)
                }
            },
            onSetVirtualDisplayPatch = { enabled ->
                writeSetting(ColorOsSuiteConfig.KEY_VDISPLAY_PATCH, if (enabled) "1" else "0", "后台虚拟屏兼容补丁") {
                    it.copy(virtualDisplayPatchEnabled = enabled)
                }
            },
        )
        ColorOsRoute.AI_MEMORY -> AiMemorySubPage(
            settings = settings,
            busy = busy,
            notice = notice,
            probeResult = memoryProbeResult,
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
                        memoryProbeResult = res.fold(
                            onSuccess = { obj ->
                                val ok = obj["ok"]?.jsonPrimitive?.content == "true"
                                if (!ok) {
                                    "查询返回错误：${obj["error"]?.jsonPrimitive?.content ?: "unknown"}"
                                } else {
                                    val arr = obj["memories"]?.jsonArray
                                    "连接成功！最近读取到 ${arr?.size ?: 0} 条 ColorOS 闪记记录。"
                                }
                            },
                            onFailure = { "连接失败：${it.message ?: it.javaClass.simpleName}" },
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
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
            onBack = { route = ColorOsRoute.HOME },
            onRefresh = { refreshAll(showFeedback = true) },
            onMigrateLegacy = {
                if (busy) return@DiagnosticsSubPage
                busy = true
                notice = null
                scope.launch {
                    try {
                        val cmd = "${ColorOsSuiteConfig.buildSecureGetCommand(ColorOsSuiteConfig.LEGACY_POWER_MODE)}"
                        val res = withContext(Dispatchers.IO) {
                            context.terminal.exec(cmd, mode = TerminalMode.ROOT, timeoutMs = 8_000L)
                        }
                        val legacy = res.stdout.trim().takeUnless { it.isBlank() || it == "null" }
                        if (legacy != null) {
                            val mode = ColorOsSuiteConfig.parseWakeupMode(legacy, WakeupMode.ASSIST)
                            val putRes = withContext(Dispatchers.IO) {
                                context.terminal.exec(
                                    ColorOsSuiteConfig.buildSecurePutCommand(ColorOsSuiteConfig.KEY_POWER_MODE, mode.wireValue),
                                    mode = TerminalMode.ROOT,
                                    timeoutMs = 8_000L,
                                )
                            }
                            if (putRes.isSuccess) {
                                settings = settings.copy(powerMode = mode)
                                notice = "已从旧插件迁移电源键配置：${mode.label()}"
                            } else {
                                notice = "迁移写入失败，请检查 Root 权限。"
                            }
                        } else {
                            notice = "未检测到旧版 coloroswakeup 的遗留配置。"
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } finally {
                        busy = false
                    }
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomeDashboardPage(
    settings: ColorOsSuiteSettings,
    slotStatuses: Map<String, HookSlotStatus>,
    busy: Boolean,
    notice: String?,
    onRefresh: () -> Unit,
    onNavigate: (ColorOsRoute) -> Unit,
) {
    val activeCount = ColorOsSuiteConfig.ALL_TARGETS.count { slotStatuses[it]?.state == HookRuntimeState.ACTIVE }
    ThetaSettingsPage(
        title = "ColorOS 深度集成套件",
        subtitle = "统一接管唤醒、识屏、系统守护、虚拟屏与闪记记忆库",
    ) {
        if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
        notice?.let {
            ThetaText(it, Modifier.padding(horizontal = 4.dp), role = ThetaTextRole.BODY_SMALL, color = ThetaUi.tokens.primary)
        }
        ThetaCard {
            Column(
                Modifier.fillMaxWidth().padding(ThetaUi.tokens.pageInset),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    ThetaText("Hook 槽位运行总览", role = ThetaTextRole.TITLE_MEDIUM)
                    ThetaStatusBadge(
                        label = "$activeCount / ${ColorOsSuiteConfig.ALL_TARGETS.size} 已激活",
                        positive = activeCount > 0,
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ColorOsSuiteConfig.ALL_TARGETS.forEach { target ->
                        val st = slotStatuses[target]?.state ?: HookRuntimeState.UNKNOWN
                        ThetaStatusBadge(
                            label = "${targetShortName(target)} · ${stateShortLabel(st)}",
                            positive = st == HookRuntimeState.ACTIVE,
                        )
                    }
                }
                ThetaTonalButton(onClick = onRefresh, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    ThetaText("刷新 Hook 运行态")
                }
            }
        }

        ThetaSectionTitle("功能模块")
        ThetaCard {
            ThetaLinkRow(
                title = "唤醒与快捷手势",
                summary = "电源键：${settings.powerMode.label()} · 小布：${settings.breenoMode.label()} · 识屏：${settings.directMode.label()}",
                onClick = { onNavigate(ColorOsRoute.WAKEUP) },
            )
            ThetaDivider()
            ThetaLinkRow(
                title = "系统守护与虚拟屏",
                summary = "无障碍防杀：${flagLabel(settings.a11yGuardEnabled)} · 虚拟屏补丁：${flagLabel(settings.virtualDisplayPatchEnabled)}",
                onClick = { onNavigate(ColorOsRoute.SYSTEM_GUARDS) },
            )
            ThetaDivider()
            ThetaLinkRow(
                title = "ColorOS 闪记 / AI 记忆库",
                summary = if (settings.aiMemoryEnabled) "已向 Theta Agent 开放只读检索工具" else "已关闭",
                onClick = { onNavigate(ColorOsRoute.AI_MEMORY) },
            )
            ThetaDivider()
            ThetaLinkRow(
                title = "LSPosed 作用域与实时日志",
                summary = "逐槽位诊断状态、日志排查与旧插件配置迁移",
                onClick = { onNavigate(ColorOsRoute.DIAGNOSTICS) },
            )
        }

        ThetaHintText(
            "提示：请先在 Theta 扩展详情页点击「发布内嵌 Hook」，并在 LSPosed 管理器中勾选本模块所需作用域（系统框架、系统界面、小布助手、小布识屏、小布记忆），重启后生效；模式开关修改实时生效无需重启。",
        )
    }
}

@Composable
private fun WakeupSubPage(
    settings: ColorOsSuiteSettings,
    busy: Boolean,
    notice: String?,
    onBack: () -> Unit,
    onSetPower: (WakeupMode) -> Unit,
    onSetBreeno: (WakeupMode) -> Unit,
    onSetDirect: (WakeupMode) -> Unit,
    onSetSysuiNav: (WakeupMode) -> Unit,
    onSetSysuiHaptic: (Boolean) -> Unit,
    onTestWakeup: () -> Unit,
) {
    ThetaSettingsPage(title = "唤醒与快捷手势", onBack = onBack) {
        if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
        notice?.let {
            ThetaText(it, Modifier.padding(horizontal = 4.dp), role = ThetaTextRole.BODY_SMALL, color = ThetaUi.tokens.primary)
        }
        WakeupModeCard("电源键长按唤醒（system）", settings.powerMode, !busy, onSetPower)
        WakeupModeCard("小布语音 & 耳机唤醒（com.heytap.speechassist）", settings.breenoMode, !busy, onSetBreeno)
        WakeupModeCard("ColorOS 识屏 / 小布直达（com.coloros.colordirectservice）", settings.directMode, !busy, onSetDirect)
        WakeupModeCard("SystemUI 导航栏手势唤醒（com.android.systemui）", settings.sysuiNavMode, !busy, onSetSysuiNav)
        ThetaCard {
            ThetaSwitchRow(
                title = "导航栏手势唤醒启用原生震动反馈",
                subtitle = "调用 ColorOS VibrationHelper 线性马达轻震",
                checked = settings.sysuiHaptic,
                onCheckedChange = onSetSysuiHaptic,
                enabled = !busy && settings.sysuiNavMode != WakeupMode.OFF,
            )
        }
        ThetaPrimaryButton(onClick = onTestWakeup, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            ThetaText("测试拉起 Theta 快捷唤醒")
        }
    }
}

@Composable
private fun WakeupModeCard(
    sectionTitle: String,
    selected: WakeupMode,
    enabled: Boolean,
    onSelect: (WakeupMode) -> Unit,
) {
    ThetaSectionTitle(sectionTitle)
    ThetaCard {
        WakeupMode.entries.forEachIndexed { index, mode ->
            if (index > 0) ThetaDivider()
            ThetaRadioRow(
                label = mode.label(),
                subtitle = mode.description(),
                selected = selected == mode,
                enabled = enabled,
                onClick = { if (selected != mode) onSelect(mode) },
            )
        }
    }
}

@Composable
private fun SystemGuardsSubPage(
    settings: ColorOsSuiteSettings,
    busy: Boolean,
    notice: String?,
    onBack: () -> Unit,
    onSetA11yGuard: (Boolean) -> Unit,
    onSetVirtualDisplayPatch: (Boolean) -> Unit,
) {
    ThetaSettingsPage(title = "系统守护与虚拟屏", onBack = onBack) {
        if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
        notice?.let {
            ThetaText(it, Modifier.padding(horizontal = 4.dp), role = ThetaTextRole.BODY_SMALL, color = ThetaUi.tokens.primary)
        }
        ThetaSectionTitle("system_server 增强补丁")
        ThetaCard {
            ThetaSwitchRow(
                title = "无障碍服务防杀守护",
                subtitle = "监控 ENABLED_ACCESSIBILITY_SERVICES，被 ColorOS 后台误清理时自动恢复 ThetaAccessibilityService",
                checked = settings.a11yGuardEnabled,
                onCheckedChange = onSetA11yGuard,
                enabled = !busy,
            )
            ThetaDivider()
            ThetaSwitchRow(
                title = "后台虚拟屏系统兼容补丁",
                subtitle = "在 DisplayManagerService 与 ATMS 中为「Theta background」保留信任与触控标志，避免后台自动任务被 ColorOS 拦截",
                checked = settings.virtualDisplayPatchEnabled,
                onCheckedChange = onSetVirtualDisplayPatch,
                enabled = !busy,
            )
        }
        ThetaHintText("以上两项运行在 system_server 作用域中。首次开启需确保 LSPosed 已勾选「系统框架」并重启系统。")
    }
}

@Composable
private fun AiMemorySubPage(
    settings: ColorOsSuiteSettings,
    busy: Boolean,
    notice: String?,
    probeResult: String?,
    onBack: () -> Unit,
    onSetEnabled: (Boolean) -> Unit,
    onProbe: () -> Unit,
) {
    ThetaSettingsPage(title = "ColorOS 闪记 / AI 记忆库", onBack = onBack) {
        if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
        notice?.let {
            ThetaText(it, Modifier.padding(horizontal = 4.dp), role = ThetaTextRole.BODY_SMALL, color = ThetaUi.tokens.primary)
        }
        ThetaCard {
            ThetaSwitchRow(
                title = "启用小布记忆只读桥接",
                subtitle = "允许 Theta 通过 coloros_memory_search / coloros_memory_get 工具搜索你的闪记笔记、截图 OCR 与收藏地点",
                checked = settings.aiMemoryEnabled,
                onCheckedChange = onSetEnabled,
                enabled = !busy,
            )
        }
        ThetaSecondaryButton(onClick = onProbe, enabled = !busy && settings.aiMemoryEnabled, modifier = Modifier.fillMaxWidth()) {
            ThetaText("测试读取最近 3 条闪记记录")
        }
        probeResult?.let { msg ->
            ThetaCard {
                ThetaText(msg, Modifier.fillMaxWidth().padding(ThetaUi.tokens.pageInset), role = ThetaTextRole.BODY_SMALL)
            }
        }
        ThetaHintText("安全边界：com.oplus.aimemory 内的 DataShareProvider 桥接仅放行 Root 与 Theta 自身 UID，且所有 SQL 查询严格只读并限制返回大小。")
    }
}

@Composable
private fun DiagnosticsSubPage(
    slotStatuses: Map<String, HookSlotStatus>,
    busy: Boolean,
    notice: String?,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onMigrateLegacy: () -> Unit,
) {
    ThetaSettingsPage(title = "Hook 状态与诊断日志", onBack = onBack) {
        if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
        notice?.let {
            ThetaText(it, Modifier.padding(horizontal = 4.dp), role = ThetaTextRole.BODY_SMALL, color = ThetaUi.tokens.primary)
        }
        ThetaCard {
            Column(Modifier.fillMaxWidth().padding(ThetaUi.tokens.pageInset), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ThetaPrimaryButton(onClick = onRefresh, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    ThetaText("刷新全部 5 个槽位状态")
                }
                ThetaSecondaryButton(onClick = onMigrateLegacy, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    ThetaText("从旧版 coloroswakeup 迁移配置")
                }
            }
        }

        ColorOsSuiteConfig.ALL_TARGETS.forEach { target ->
            val slot = slotStatuses[target]
            ThetaSectionTitle("${targetShortName(target)} ($target)")
            ThetaCard {
                Column(Modifier.fillMaxWidth().padding(ThetaUi.tokens.pageInset), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        ThetaText(
                            text = if (slot != null) "发布 v${slot.publishedVersionCode} / 运行 ${slot.loadedVersionCode?.let { "v$it" } ?: "未加载"}"
                            else "尚未发布到宿主 Hook 槽位",
                            role = ThetaTextRole.BODY_MEDIUM,
                        )
                        ThetaStatusBadge(
                            label = stateShortLabel(slot?.state ?: HookRuntimeState.NOT_PUBLISHED),
                            positive = slot?.state == HookRuntimeState.ACTIVE,
                        )
                    }
                    slot?.processName?.takeIf { it.isNotBlank() }?.let { proc ->
                        ThetaText("进程：$proc (PID ${slot.pid})", role = ThetaTextRole.BODY_SMALL, color = ThetaUi.tokens.onSurfaceVariant)
                    }
                    slot?.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                        ThetaText("错误：$err", role = ThetaTextRole.BODY_SMALL, color = ThetaUi.tokens.error)
                    }
                    if (!slot?.diagnosticLogs.isNullOrEmpty()) {
                        ThetaDivider(insetStart = 0.dp)
                        slot!!.diagnosticLogs.takeLast(8).forEach { logLine ->
                            ThetaText(logLine, role = ThetaTextRole.BODY_SMALL, color = ThetaUi.tokens.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

private fun WakeupMode.label(): String = when (this) {
    WakeupMode.ASSIST -> "快捷唤醒（语音/浮窗）"
    WakeupMode.MAIN -> "打开 Theta 主界面"
    WakeupMode.OFF -> "关闭（保留系统原行为）"
}

private fun WakeupMode.description(): String = when (this) {
    WakeupMode.ASSIST -> "拉起 Theta AssistActivity 快捷问答或语音输入"
    WakeupMode.MAIN -> "直接切换到 Theta 完整聊天主界面"
    WakeupMode.OFF -> "不拦截，由 ColorOS 原生处理"
}

private fun flagLabel(on: Boolean): String = if (on) "开启" else "关闭"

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
