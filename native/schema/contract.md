# Rolithax Schema 1–3 native runtime

本文件只定义原生库/CLI 的 ABI、JSON 协议与运行时事实。插件作者规则（manifest 字段、XML 控件、YAML/Lua、命令/参数、资产与动作）以 [Rolithax Schema SDK 格式规范](https://github.com/WLudy1012/rolithax-console-sdk/blob/main/spec/format.md) 为唯一规范；SDK 的 `check`/`validate`、`replay` 与宿主使用同一个 C++ 引擎。

## C ABI 与 CLI

Native library: `rolithax_schema`; CLI: `rolithax-schema`. CLI 从 stdin 逐行读取 JSON 请求，并逐行向 stdout 输出 JSON 响应；一个进程持有同一个会话直到 EOF。stdout 不写诊断信息。

C ABI：`uint64_t rolithax_schema_create()`、`void rolithax_schema_destroy(uint64_t)`、`char* rolithax_schema_request(uint64_t, const char*)`、`void rolithax_schema_free(char*)`。返回字符串为 UTF-8。响应为 `{"ok":true,"data":...}` 或 `{"ok":false,"error":{"file":"...","line":1,"message":"..."}}`。单个请求在 C ABI 侧上限 512 KiB；同一会话的请求串行处理，销毁会话不会中断已在执行的请求。

## 请求与操作

请求为 JSON 对象，按 `op` 分派。可用根字段：

`op`、`source`、`allowedCommands`、`text`、`lines`、`actionId`、`arguments`、`expectedRevision`、`eventType`、`result`。

`source` 为 `{manifest, ui, rules, lua}`；`rules`/`lua` 缺省为空。操作全集：

| `op` | 请求关键字段 | 返回 |
| --- | --- | --- |
| `version` | — | `minSdk`、`maxSdk`、`runtimeVersion`、`maxLogBatch`、`features` |
| `inspect` | `source` | manifest/布局元数据（见下）；不安装、不保留状态 |
| `reload` | `source`、可选 `allowedCommands` | 校验并回放历史后替换插件，返回 `snapshot` |
| `log` | `text` | 是否改变状态的布尔值；>8192 B 触发 `gap` |
| `logs` | `lines`（字符串数组，≤128） | 改变状态的行数 |
| `snapshot` | — | `revision`、`packageRevision`、`pluginId`、`title`、`stale`、`nodes`、`values`、`evidence` |
| `command` | `actionId`、可选 `arguments`、可选 `expectedRevision` | 匹配授权、参数与 revision 时返回命令字符串，否则 `null` |
| `prepareAction` | `actionId`、`expectedRevision`、可选空 `arguments` | 授权且 revision 匹配时返回动作描述对象，否则 `null` |
| `event` | `expectedRevision`、`eventType`（`preflight`/`action`）、`result` | 是否改变状态；仅 SDK 3 Lua 插件接受 |
| `gap` | — | 标记 stale，返回是否首次标记 |
| `reset` | — | 用同一包/授权重建会话，清空日志历史并恢复 initial/非 stale（**不**重放历史）；递增 `packageRevision` |
| `restore` | — | 恢复内置 Paper 面板（全部命令授权） |

`inspect` 返回 `id`、`version`、`server`、`title`、`nodes`、`initial`、`commands`（动作 ID → 命令模板）、`engine`、`sdkVersion`；SDK 3 另包含 `name`、`description`、`authors`、`license`、`homepage`、`icon`、`compatibility`（若有）、`assets`、`actions`、`preflight`。`inspect` 不拒绝保留 ID `rolithax.paper`；`reload` 会拒绝。

## 权限与版本语义

- `reload.allowedCommands` 同时接受命令与 `actions` ID，SDK 1/2 最多 128 项，SDK 3 最多 256 项；`restore` 是唯一自动授予全部命令的入口。未知授权 ID 拒绝。
- `command` 的 `expectedRevision` 在协议层可省略（兼容旧客户端，`null` 同样视为省略），此时不做 revision 校验；0.1.0 宿主/客户端**必须始终发送**当前 `packageRevision`，`prepareAction` 与 `event` 必须携带且精确匹配。`reload`/`reset` 递增 `packageRevision`，旧确认因此失效。
- `prepareAction` 的 `arguments` 只能是缺省或 `{}`；`command.arguments` 必须为字符串值对象（≤128 项），参数集合必须与命令声明的 `inputs` 完全一致。`command` 只解析控制台命令，`prepareAction` 只解析 `actions`。
- `event` 仅在 SDK 3 且 `engine: lua` 时可用；`result` 为 JSON 对象，序列化后 ≤16 KiB、≤256 个值、嵌套深度 ≤6、键 ≤128 B。它只更新已声明字段，不授予权限或派发动作。

## 运行限制与能力

- `version` 当前返回 `minSdk: 1`、`maxSdk: 3`、`runtimeVersion: "0.1.0"`、`maxLogBatch: 128`、`features: ["yaml.exclude", "yaml.boolean", "logs.extended-headers"]`。
- 单行日志 >8192 B 触发 `gap`（不进入状态）；日志历史最多 256 行 / 256 KiB。`gap` 后 `snapshot.stale` 为 true；后续有效日志不会自动清除 stale。
- 格式与预算事实：SDK 1 manifest 只允许 `id/version/sdkVersion/server` 且 ≤8 KiB；SDK 2/3 manifest ≤16 KiB；SDK 1/2 包与未压缩总量 ≤512 KiB；SDK 3 定义 + 全部声明资产（含外链 `size`）≤128 MiB、生成/下载的 ZIP ≤128 MiB、安装时 ZIP + 外链资产下载 ≤128 MiB。完整控件、规则、动作与媒体规则见 SDK 规范。
- Lua 5.5.1：脚本内存预算 4 MiB（加载阶段另有 256 KiB 宿主状态副本预留，回调期间不再提供）、100000 个工作单位、25 ms 截止时间，按加载/回调分别计时；违规不提交更新，热替换失败保留旧包与授权。模式、库与沙箱限制见 SDK 规范。
- 原生运行时不打开文件、不发起网络请求、不启动进程。SDK 3 的媒体、文件动作与宿主机任务由宿主校验/下载/确认；`prepareAction` 只返回声明，不执行。

## 兼容范围

SDK 1、2、3 的 manifest、布局与引擎行为保持兼容；SDK 2 增加多参数命令与 Lua，SDK 3 增加媒体、组合控件、`actions`/`preflight` 与 Lua 结果回调。SDK 工具链 0.1.0 的 `doctor` 要求目标引擎 `maxSdk >= 3`；只支持旧格式的宿主仍可加载其原生范围内的插件。
