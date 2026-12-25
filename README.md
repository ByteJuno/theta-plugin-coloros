# ColorOS 深度集成套件 (`io.github.bytejuno.theta.plugin.coloros`)

适用于 **Theta (API Level 2)** 的统一 ColorOS 深度 Hook 与系统集成插件（Hybrid Dex + Multi-Target Hook APK），合并并升级原 `coloroswakeup`，完整覆盖 ColorOS 生态的本地深度适配（不含 Google / Gemini 唤醒）。

## 包含能力

| 目标作用域 | 能力 | 说明 |
|---|---|---|
| `system` | 电源键长按唤醒 | 拦截 `PhoneWindowManagerExtImpl.startSpeech` 与 `OplusSpeechHandler.handleMessage`，支持快捷唤醒 / 打开主界面 / 关闭，带防抖与原生触感反馈 |
| `system` | 无障碍防杀守护 | 监听 `ENABLED_ACCESSIBILITY_SERVICES`，当 ColorOS 后台清理误撤掉 `ThetaAccessibilityService` 时自动恢复 |
| `system` | 后台虚拟屏兼容补丁 | 为 `Theta background` 虚拟屏保留信任与触控标志，提升 ColorOS 15/16/17 下后台控屏任务稳定性 |
| `com.android.systemui` | 导航栏手势唤醒 | 可选接管底部导航栏助手手势并调用 ColorOS 原生 `VibrationHelper` 震动反馈 |
| `com.heytap.speechassist` | 小布语音 & 耳机唤醒 | 拦截小布唤醒与语音入口并转交 Theta（保留小布设置/隐私页可正常访问） |
| `com.coloros.colordirectservice` | ColorOS 识屏 / 小布直达 | 拦截识屏直达触发并转交 Theta 处理 |
| `com.oplus.aimemory` | ColorOS 闪记 / 小布记忆库 | 严格 UID 鉴权的只读 `DataShareProvider` 桥接，向 Theta Agent 注册 `coloros_memory_search` 与 `coloros_memory_get` 工具 |

## 原生多级设置体验

插件设置页完全使用 `ThetaUi.SettingsPage` 构建多级导航（首页总览 → 唤醒与快捷手势 / 系统守护与虚拟屏 / 闪记记忆库 / Hook 状态与日志诊断），自动继承 Theta 的 Miuix / Material 3 主题以及原生滑动返回与预测返回手势。

## 构建与校验

本仓库通过 GitHub Actions (`.github/workflows/plugin.yml`) 拉取 `ByteJuno/Theta` 发布本地 `theta-sdk`，运行单元测试、构建 Release APK，并执行 `plugin-scanner` 静态扫描校验。

## 许可证

MITNC-1.0（见 [LICENSE](LICENSE)）。
