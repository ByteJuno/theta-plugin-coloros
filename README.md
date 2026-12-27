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
| `system` | 电源键长按唤醒 | 仅拦截 `OplusSpeechHandler.handleMessage` 的 `what == 0x3f3` 与 `PhoneWindowManagerExtImpl.startSpeech`，带防抖与原生触感反馈；目标界面由宿主「助手唤醒」决定 |
| `system` | 后台虚拟屏兼容补丁 | 为 `Theta background` 虚拟屏原地补充信任与触控 flags，不重建配置对象、不覆盖 surface，提升 ColorOS 15/16/17 下后台控屏任务稳定性 |
| `com.android.systemui` | 导航栏手势唤醒 | 可选接管底部导航栏助手手势，唤醒成功后可轻震反馈 |
| `com.heytap.speechassist` | 小布语音 & 耳机唤醒 | 拦截小布唤醒与语音入口并转交 Theta（保留小布设置/隐私页可正常访问） |
| `com.coloros.colordirectservice` | ColorOS 识屏 / 小布直达 | 拦截识屏直达触发并转交 Theta 处理 |
| `com.oplus.aimemory` | ColorOS 闪记 / 小布记忆库 | 严格 UID 鉴权的只读 `DataShareProvider` 桥接，向 Theta Agent 注册 `coloros_memory_search` 与 `coloros_memory_get` 工具 |

插件设置页为每个触发源只保留「启用 / 关闭」开关（兼容读取 1.0 的 `assist` / `main` / `off` 旧值），不再保存重复的「快捷唤醒 / 主界面 / 关闭」三态目标；诊断页仅展示本插件自身的槽位状态。

电源键和导航手势跟随系统触感反馈开关。日志 `haptic=touch-requested` 表示已请求 Android 触感（不保证马达实际动作）；标准接口不可用时回退到系统策略或 ColorOS `VibrationHelper`，记录 `native-requested` 或 `failed`。`system-off` / `plugin-off` 表示相应开关已关闭。

## 原生多级设置体验

插件设置页完全使用 `ThetaUi.SettingsPage` 构建多级导航（首页总览 → 唤醒与快捷手势 / 虚拟屏兼容补丁 / 闪记记忆库 / Hook 状态与日志诊断），自动继承 Theta 的 Miuix / Material 3 主题以及原生滑动返回与预测返回手势。

## 构建与校验

本仓库通过 GitHub Actions (`.github/workflows/plugin.yml`) 拉取 `ByteJuno/Theta` 发布本地 `theta-sdk`，运行单元测试、构建 Release APK，并执行 `plugin-scanner` 静态扫描校验。

## 许可证

MITNC-1.0（见 [LICENSE](LICENSE)）。
