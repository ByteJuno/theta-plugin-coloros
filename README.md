# ColorOS 深度集成套件 (`io.github.bytejuno.theta.plugin.coloros`)

适用于 **Theta (API Level 2)** 的统一 ColorOS 深度 Hook 与系统集成插件（Hybrid Dex + Multi-Target Hook APK），合并并升级原 `coloroswakeup`，覆盖 ColorOS 生态的本地深度适配。

## 1.5.0 导航条长按

在「唤醒与快捷手势」独立开启「长按导航条使用 Google 一圈即搜」。默认关闭，只处理 SystemUI 的导航条长按识屏回调。底角助手手势继续跟随 Theta 唤醒开关。需在系统中启用 Google 应用，系统识屏服务应配置为 Google 且授权 SystemUI 使用，系统可能向 Google 提供屏幕内容。插件不读取屏幕、不转发助手文本，也不更改默认助理。未检测到 Google 入口、系统拒绝调用或服务接口不兼容时保留原长按操作。系统接受请求不代表界面一定出现，请在目标 ROM 上确认。

## 1.4.0 系统闹钟

在「闪记与个人资料」中分别开启读取、修改权限，默认关闭。停用读取会一并撤销修改。闹钟标签和时间会进入对话，可能发给当前模型。

- `coloros_alarms` 分页查询当前用户的闹钟。默认包含已停用项，支持按标签、时分和启用状态筛选。
- `coloros_alarm_change` 使用列表中的单个 `alarm_id` 改时、启用、停用或永久删除。只允许交互会话。核对提示后逐次确认，目标在等待期间变化会取消操作。新建闹钟继续使用 Theta 自带的工具。
- 使用系统时钟的 `com.oplus.alarmclock.ai` 接口。部分 ROM 可能拒绝宿主访问。插件遵循系统授权，不直接修改数据库。改时若触发自动启用，插件会尝试恢复原停用状态。回读失败或状态不一致时请到系统时钟核查，避免重复操作。

## 1.3.0 系统便签和个人资料

在「闪记与个人资料」页按来源打开所需开关。默认全部关闭。所有新增工具只在交互会话运行，结果会进入当前对话，可能发给当前模型。关闭来源会阻止后续访问，不清除已保存的对话。

- `coloros_notes` 按字面关键词查标题和正文，或用 `note_id` 阅读单条。可按最后修改时间筛选，start_ms 包含起点，end_ms 不含终点。sort 默认为 newest，也可选 oldest。每页最多 30 条，保持筛选条件不变，用 next_offset 翻页。偏移最多 10,000，超过后请缩小时间范围。只查系统便签当前记录，排除回收站与已删除记录。需要系统便签向宿主开放相应接口。
- `coloros_note_change` 新建纯文本便签，或按上次读取的 `note_id` 和 `updated_ms` 移入回收站。读写分别授权，每次写入前显示内容并要求确认。关闭读取会一并取消写入授权。提供程序返回异常时请先查看系统便签，避免重复提交。
- `coloros_personal_search` 只读查询单个来源。可查账单、航班、列车、酒店、待办和下表的系统索引。需要用户授权 Root、可用的 sqlite3（支持 JSON）和兼容的 ColorOS DMP 明文索引。每次查一个来源，按交易时间、计划出发、入住、待办开始或下表的时间限定范围。使用 Unix 毫秒，含起点不含终点，最多 366 天。索引可能延迟或缺失，不能确认实时状态。
- 账单使用人民币元，`summary=true` 按支出、收入、转账与未分类分组，使用记录原始金额。超过 1000 条或金额无效时不返回部分汇总。交易状态不用于推算退款和净支出。

- 列表每页默认 10 条，最多 30 条。按时间和记录编号排序，`sort` 可选 `newest`（默认）或 `oldest`。有下一页时保持来源、时间、关键词、排序不变，将 `next_offset` 作为 `offset` 传回。起点最多 10000，达到上限后请缩小时间范围。系统索引会变化，跨页可能遇到重复或缺失。汇总需移除分页和排序参数。
- 用返回的 `ref` 和原来的 `source`、`start_ms`、`end_ms` 回查单条记录。列表中每个普通文本字段最多 160 个字符，回查最多 1024 个字符。引用仅用于定位，仍需授权并核对来源、编号、时间与有效性。记录消失或匹配不唯一时请重新检索。回查仅返回同一组字段，不能修改原始记录。

每项授权初始关闭，已有授权不会覆盖新增来源。返回的 `time_basis` 说明 `time_ms` 的含义。资料只来自系统已建立的索引，无法保证原文件仍然存在。缺少需要的字段时会报告查询失败。

| 来源 | 按什么时间筛选 | 返回范围 |
| --- | --- | --- |
| `calendar_todos` | 计划开始 | 待办、来源应用和计划结束时间，不能据此判断完成状态 |
| `daily_events` | 系统推断的开始时间 | 活动和简述，需自行确认 |
| `memory_collections` | 写入索引 | 合集名称与摘要，无法据此推断创建时间 |
| `coloros_recordings` | 录音修改 | 名称、文件夹、时长和转写、摘要可用标记 |
| `files` | 最后修改 | 文件名、标题和大小 |
| `app_files` | 文件系统记录时间 | 文件名、来源应用和大小 |
| `photos` | 图片修改 | 标题、相册、标签和图片描述，仅限图片类别 |

文件、录音和照片查询不会打开原文件，也不返回存储路径、录音正文、图片识别文字或坐标。索引描述和摘要也可能包含个人信息。

字段和操作语义参考 [Mangi-11/Eta](https://github.com/Mangi-11/Eta/tree/114ef8bd37534a30023d1cf698df48eb69abbb5a)，按 Theta SDK 单独实现。DMP 路径、表和列固定，调用端无法传文件名和 SQL。插件不复制系统数据库，也不降级读取其他来源。

## 与 Theta 内置设置的分工

插件负责 **ColorOS 系统侧触发源、兼容补丁与经授权的本机资料查询**，以下能力统一沿用 Theta 宿主内置设置，不再在插件内重复实现：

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

## 主动简报中的小布记忆

在支持此来源的 Theta 版本中，用户可在主动简报设置里单独开启小布记忆。插件和闪记记忆库桥接都需要启用。更新插件后，需要让对应的 Hook 生效。旧版桥接会拒绝新操作。

只读工具 `coloros_memory_search` 的 `brief_summaries` 操作不接受其他参数。它在小布进程内仅选取最近 5 条有效记录的标题和摘要，每条最多 160 个 UTF-16 代码单元。查询不会读取正文、OCR、地点或关联表，也不会返回记录编号。缺少摘要和标题列或无法确定顺序时跳过。常规搜索和详情接口保持原有用途。
