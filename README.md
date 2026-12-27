# ColorOS 深度集成套件 (`io.github.bytejuno.theta.plugin.coloros`)

适用于 **Theta (API Level 2)** 的统一 ColorOS 深度 Hook 与系统集成插件（Hybrid Dex + Multi-Target Hook APK），合并并升级原 `coloroswakeup`，覆盖 ColorOS 生态的本地深度适配（不含 Google / Gemini 唤醒）。

## 与 Theta 内置设置的分工

插件只负责 **ColorOS 系统侧触发源的拦截与兼容补丁**，以下能力统一沿用 Theta 宿主内置设置，不再在插件内重复实现：

| 需求 | 请使用 Theta 内置设置 | 插件侧行为 |
|---|---|---|
| 唤醒后打开底部快捷提问还是完整聊天、是否自动开始语音听写 | 设置 → 语音与朗读 → 助手唤醒 | 所有唤醒统一走宿主 `ACTION_ASSIST` / `launchThetaWakeup`，不再自选 `MainActivity` 或 `AssistActivity` |
| 无障碍服务被后台清理后自动恢复 | 设置 → 设备权限 → 屏幕控制与 Root → 无障碍增强 → 无障碍自动保持 | 已移除插件内的 `AccessibilityGuardHook` 与对应开关 |
| 电源键唤醒 | 若同时使用独立的 Theta Power 插件，由其接管 | 检测到 Theta Power 已启用（`theta_power_v2_mode`）时，本插件电源键 Hook 自动让位，避免重复唤醒 |

## 包含能力

| 目标作用域 | 能力 | 说明 |
|---|---|---|
| `system` | 电源键长按唤醒 | 优先 `OplusSpeechHandler.handleMessage` 的 `what == 0x3f3`，无法安装时再接入 `startSpeech(int,int,long)`，成功后防抖 |
| `system` | 后台虚拟屏兼容补丁 | 仅为 `Theta background` 原地补充触控和内容隔离标志；不覆盖宿主 TRUSTED 降级，不修改系统权限检查 |
| `com.android.systemui` | 导航栏手势唤醒 | 可选接管 `OplusOcrScreenBusiness.onLongPressed()` 和助手手势，唤醒成功后可轻震反馈 |
| `com.heytap.speechassist` | 小布语音 & 耳机唤醒 | 仅识别助手动作或专用唤醒页，已有识别文本作为草稿，不自动发送 |
| `com.coloros.colordirectservice` | 双指识屏 | 仅在 CollectInfoActivity 收到明确双指手势时唤起 Theta，转交已有文本，不主动截图或执行 OCR |
| `com.oplus.aimemory` | ColorOS 闪记 / 小布记忆库 | 严格 UID 鉴权的只读 `DataShareProvider` 桥接，向 Theta Agent 注册 `coloros_memory_search` 与 `coloros_memory_get` 工具 |

插件设置页为每个触发源只保留「启用 / 关闭」开关（兼容读取 1.0 的 `assist` / `main` / `off` 旧值），不再保存重复的「快捷唤醒 / 主界面 / 关闭」三态目标；诊断页仅展示本插件自身的槽位状态。

电源键和导航手势跟随系统触感反馈开关。日志 `haptic=touch-requested` 表示已请求 Android 触感（不保证马达实际动作）；标准接口不可用时回退到系统策略或 ColorOS `VibrationHelper`，记录 `native-requested` 或 `failed`。`system-off` / `plugin-off` 表示相应开关已关闭。

## 1.1.5 移植范围与验证

对照 [Mangi-11/Eta 379d7f5](https://github.com/Mangi-11/Eta/tree/379d7f53a2ab709abcdc907a5215154ca8190d29) 的 ColorOS 系统接口及闪记字段独立适配 Theta SDK。保持 Theta 的助手目标，未引入 Eta 的 Google 圈选搜索、默认助手修改或 DexKit 原生依赖。小布 Activity 兼容路径为本插件自有功能。加密闪记仅借用路径匹配且已打开的 Room 连接，混淆类或关闭的连接可能不可用。

升级后重启相关作用域（系统框架建议重启设备）。分别验证电源键、导航条长按、双指和普通单指操作；关闭手势开关后应保留原操作。测试按钮只检查宿主入口和本机触感。闪记请先打开一次原应用，使用诊断探测并核对关键词、回收站过滤。旧版本的 Hook 进程需要重启后才能解析新请求。

## 原生多级设置体验

插件设置页完全使用 `ThetaUi.SettingsPage` 构建多级导航（首页总览 → 唤醒与快捷手势 / 虚拟屏兼容补丁 / 闪记记忆库 / Hook 状态与日志诊断），自动继承 Theta 的 Miuix / Material 3 主题以及原生滑动返回与预测返回手势。

## 构建与校验

本仓库通过 GitHub Actions (`.github/workflows/plugin.yml`) 拉取 `ByteJuno/Theta` 发布本地 `theta-sdk`，运行单元测试、构建 Release APK，并执行 `plugin-scanner` 静态扫描校验。

## 许可证

MITNC-1.0（见 [LICENSE](LICENSE)）。
