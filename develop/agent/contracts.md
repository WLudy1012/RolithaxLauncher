# 外部接口与协议契约

## Daemon REST

Daemon 接口使用统一响应包装：

```json
{
  "code": 200,
  "message": "...",
  "data": {}
}
```

客户端模型应通过 `ApiResponse<T>` 解包 `data`，不能把整个响应体直接当作业务对象。常用契约包括：

- 状态：`GET /api/status`
- 实例：`GET /api/instance/list`、`GET /api/instance/info?id=...`
- 实例动作：`POST /api/instance/action`
- 创建与取消使用 `POST /api/instance/createServer` 和 `POST /api/instance/cancelCreation`。MSLX 1.7.8 的 `data.serverId` 是正整数，旧环境也可能返回字符串。共享核心统一转换为非空字符串，供创建进度 Hub 的 `TrackServer` 使用。提交后无法读取任务 ID 时，应先刷新实例列表再考虑重试。
- Windows 在启动 MSLX 实例前先打开控制台，接收 `RequireEULA` 后显示阅读入口。只有用户在对话框中明确同意，才向该实例发送 `agreeEula?true`。MSLX 1.7.8 只写入协议文件。收到成功响应后重新读取实例状态，若仍是原连接、原实例且状态为已停止，再发送 `start`。普通启动、创建和安装资源均不代签协议。
- 删除：`POST /api/instance/delete`，删除参数放在 JSON 请求体中
- 文件：`/api/files/instance/...`、`/api/files/upload/...`
- Java：`GET /api/java/list`
- 用户与管理：`/api/user/...`、`/api/admin/user/...`
- FRP：`GET /api/frp/list`

认证凭据由统一网络客户端注入并从安全存储读取；文档、日志、异常和截图中不得出现凭据值。

MSLX Daemon v1.7.8 仍用 `x-api-key` 接收 API Key。连接探测读取 `GET /api/status`，成功响应的 `data` 是对象。实例列表由独立的 `GET /api/instance/list` 提供，列表失败时保留已验证的连接并允许重试。HTTP 401 表示请求未通过认证，HTTP 403 也可能来自访问策略、权限或 IP 限制，应保留可安全展示的拒绝原因。

## 第三方面板协议

MCSL Future 使用 `/api/v2` WebSocket JSON-RPC。MCSManager 10 使用 Web 面板的用户 API。Pterodactyl 的电源和命令通过 Client API 提交，日志通过临时凭据连接 Wings。连接配置和实例模型定义在 `shared` 的 `panels` 包。 [连接方式、协议来源和功能范围](remote-panels.md)

## Windows C ABI

`windows/rolithax_core.h` 声明 WinUI 3 使用的 C ABI。会话接收 UTF-8 JSON 配置并持有独立的 REST、SignalR 客户端和流任务。操作参数为 UTF-8 JSON，返回结果包含 `ok` 和 `data`，失败返回 `error`，可附 HTTP 状态与 Daemon 业务码。

宿主通过 ABI 版本判断兼容性，使用 `rolithax_string_free` 释放返回字符串。会话由 .NET `SafeHandle` 持有，释放前等待正在进行的原生调用结束。控制台通过序号增量取回日志，文件上传和下载在原生层分块处理。

## 地址与 TLS

`ApiClient.normalizeDaemonUrl` 的默认行为是：去除首尾空白和多余斜杠；缺少协议时补 HTTPS；未明确允许明文时把 `http://` 升级为 `https://`。只有用户在连接页明确启用并确认风险后，才允许可信内网使用 HTTP。

Android 的 Daemon REST、SignalR 和 WebSocket 使用同一组按连接保存的证书指纹。`DaemonTls` 默认使用系统信任链，用户可核对并确认指定 HTTPS 主机和端口的证书，见[证书与配对规则](security.md)。MSLAPI、GitHub 等公共服务继续使用系统证书链。Retrofit 的 `baseUrl` 必须保留结尾斜杠。

## SignalR Hub

| Hub | 客户端操作 | 主要推送 |
| --- | --- | --- |
| `/api/hubs/instanceControlHub` | 按游标续接或加入实例组、发送命令 | 日志、提交回执、EULA 请求 |
| `/api/hubs/updateProgressHub` | 加入更新组 | 更新消息、进度和错误 |
| `/api/hubs/creationProgressHub` | 跟踪/取消跟踪创建任务 | 创建消息和进度 |
| `/api/hubs/system` | 开始/结束监视 | 本机与从节点 CPU、内存和时间戳 |

对象推送必须注册为对应的数据类接收。不要把对象载荷注册为 `String` 再自行解析，否则 GsonHubProtocol 可能静默丢弃参数。连接重试要带连接代际校验，旧连接关闭后不能继续写入当前状态。

共享控制台优先调用 `ResumeConsole`。支持游标的 Daemon 返回历史批次，实时日志带 `streamId` 与 `sequence`。客户端合并、排序和去重，发现缺口时向宿主发出 `ConsoleEvent.Gap`。服务端不支持该方法或回放超过上限时回退到 `JoinGroup`。回退时只缓存有限的历史尾部，丢弃日志时提示缺口。单条消息仍超过上限时结束连接并提示原因。旧版单参数日志没有来源标记，断线后的历史与实时日志可能重叠。

SignalR 协商或 WebSocket 升级明确返回 401 或 403 时，共享客户端停止自动重试。控制台将状态码交给宿主显示鉴权或权限错误。

`CommandResult` 表示 Daemon 提交结果，现有载荷没有请求 ID。面板只从日志提取显示数据。宿主负责绑定目标实例、授权和确认，重放日志或重连不会重发命令。插件文件约定见 [控制台插件 SDK](https://github.com/WLudy1012/rolithax-console-sdk)。

## MSLAPI

MSLAPI 也使用 `{ code, message, data }` 包装。服务端核心、Java 运行时和版本下载接口由 `MslJavaApi`、`MslServerCoreApi` 等专用客户端调用；字段解析必须兼容 `data` 为对象或数组的实际返回形态。请求必须使用包含 `Rolithax Launcher` 的 User-Agent，并遵守服务方公开的单 IP 限流：大陆地区 20 QPS，海外（含港澳台）100 QPS。

集成 MSLAPI 下载服务的界面需要同时展示准确署名、MSL Logo 和 `https://mslmc.cn` 官网链接。不能把 MSLAPI 当作没有归属的公共镜像，也不能绕过响应中的摘要校验。

## 更新元数据（GitHub / CNB）

更新检查的元数据源按「GitHub → CNB」回退，两者都不可用时失败关闭，不猜测版本：

- 首选 GitHub Releases API（`api.github.com`，`repos/WLudy1012/RolithaxLauncher/releases`）。
- GitHub 不可达（大陆网络常见）时回退 CNB，全部匿名可读、不经任何第三方代理：
  - tag 发现：`GET https://cnb.cool/WLudy/RolithaxLauncher/info/refs?service=git-upload-pack`，按 `refs/tags/<tag>` 提取；
  - 单个 release：优先 `GET https://cnb.cool/WLudy/RolithaxLauncher/-/releases/tags/<tag>` 并带 `Accept: application/json`（响应约 10KB，字段同 GitHub Release）；JSON 不可用时退回标签页服务端渲染的 `__NEXT_DATA__`（`props.pageProps.releasesDetailData.release`）。
- 两个源解析后走同一套渠道过滤、版本比较与 APK 资产挑选逻辑；CNB 路径单次检查最多请求 5 个标签页（按请求次数计，包含失败页）。
- 失败关闭：CNB 返回 5xx/429/408 或解析异常时必须让检查失败，不能把「元数据源不可用」当成「已是最新版本」。
- 预发布判定：`-Force` 是强制更新的稳定版；其余任何非空 tag 后缀（`-Beta`、`-Beta1`、`-rc1`）都按预发布处理。稳定渠道还会过滤 `prerelease=true` 的 Release。
- 强制更新判定：CNB 路径用全部候选 tag 的 `-Force` 后缀，加上实际取到页面的 release 说明中是否含「强制更新」（旧版兼容）。
- CNB 标签页/JSON 属于 Web 载体而非开放 API，解析失败按「该版本无可用元数据」跳过更早版本，不降级到无校验数据；请求带应用 User-Agent，响应体限 4MB。

### 镜像摘要配对

CNB 与 GitHub 各自构建同一个 tag，同名 APK 的字节与 SHA-256 不同（实测 v1.8.0–v1.8.6 均如此）。因此：

- GitHub 元数据可用时，额外补查同一 tag 的 CNB Release（一次 JSON 请求）取镜像资产自己的 SHA-256；只有查到才启用镜像下载地址，查不到就只走 GitHub。
- CNB 元数据路径的摘要与制品同源，可直接作为镜像摘要。
- 下载候选必须按「URL + 该 URL 自己的 SHA-256」成对出现，任一源校验失败只影响该源，不会拿错摘要。
- 下载重定向逐跳校验：每一跳都必须是白名单内的 HTTPS 443 地址，由客户端自行跟随，不交给 OkHttp 自动跳转。

### 更新下载域名信任

更新 APK 的下载域名由 `isTrustedUpdateHost`（`ui/update/ApkDownloader.kt`）白名单控制，防止任意主机被拉起安装：候选域名在下载前和每次重定向后都要校验，任一环节不受信即失败关闭。

- GitHub 系：`github.com`、`www.github.com`、`objects.githubusercontent.com`、`release-assets.githubusercontent.com`。
- CNB 系：`cnb.cool` 精确匹配加 `.cnb.cool` 子域后缀匹配（Release 链接会 302 到 `asset.cnb.cool`）。
- 主机名先 trim、转小写再匹配；只接受精确域名或子域后缀，`evilcnb.cool` 这类相似域名必须拒绝。
- 新增下载源时必须同步扩充白名单并补充单测；域名规则变化属于发布契约变化，需在 Release notes 说明。

Android、Windows 和 Linux 更新包均不得超过 320 MiB。每次跳转前校验 HTTPS、端口和目标主机，写完后校验摘要。Android 只清理两天前由更新器生成的 APK 和临时文件。Windows 优先采用可用的 GitHub 元数据，主源缺少安装包时只采用同标签且已知摘要一致的 CNB 资产，主源超时或不可用时可直接使用 CNB。

## Rolithax Daemon 插件

配对、图标、云端资源直装和 Schema 扩展共用插件前缀。

```text
/api/plugin/mslx-plugin-rolithax/...
```

插件包标识为 `mslx-plugin-rolithax`，最低支持的 MSLX Daemon 版本为 `1.7.3`。插件程序集、目录和前端资源继续使用 Rolithax 命名。

当前使用的路由如下。

- `/features` 供已认证用户查询配对、实例图标、资源安装和宿主机任务的 API 开关。管理员通过 `/features/{feature}` 修改状态。
- `/pair/codes`：生成一次性配对码
- `/pair/redeem` 兑换一次性配对载荷。Android 扫描二维码或粘贴 `mslxp1:` 原文，Windows 支持粘贴原文。新扩展返回 `pluginVersion`、`protocolVersion`。Android 新增配对不提交旧凭据。续配仅在用户选中同址记录后传递 `previousApiKey` 和配对标识，并沿用选中的连接 ID。
- `/icon/server/{id}`：实例图标
- `/resources/install`：在 Daemon 所在机器创建资源安装任务
- `/resources/install/{id}`：查询安装任务
- `/resources/install/{id}/cancel`：取消安装任务
- `GET /schema/capabilities` 读取扩展版本、协议号和 MCDR 布局、版本探测、宿主机任务的可用状态。
- `GET /schema/instances/{id}/layout` 读取实例相对的工作目录、MCDR 插件目录、Minecraft 插件目录、模组目录及 `server.properties` 路径。
- `POST /schema/instances/{id}/preflight` 根据 `kind` 和 `target` 查找组件版本。状态为 `found`、`missing` 或 `unknown`，找到时返回 `version`。未知时可返回当前账号有权使用的 `commandProbe`。用户确认后，客户端在同一请求中追加 `commandProbeId`，Daemon 复查元数据并在仍未知时调用预设。
- `GET /schema/instances/{id}/tasks` 列出当前账号在实例上可使用的 Worker 任务。用 `POST /schema/instances/{id}/tasks/{taskId}/run` 请求执行其中一项，请求体可为空或传入空对象。

配对、图标和资源安装默认开启，宿主机任务默认关闭。关闭资源安装后仍可查询或取消已有任务。关闭配对接口后，已配对设备仍受租约限制。实例图标 GET 端点接受 Media Scoped Token，继续按实例权限授权。Schema 实例接口使用 Daemon 实例授权和设备租约。 [Schema 动作与 Worker](rolithax-schema.md)

客户端不应恢复已移除的旧版 `/api/plugins/...` 兼容路由。资源安装由 Daemon 侧下载并落地，客户端不把远程文件先下载再上传一遍。

## 下载与文件契约

- 下载必须流式处理，不能把大型核心、整合包或图片整体读入内存。
- 可验证的下载必须提供完整 SHA-256；摘要缺失、不完整或不匹配时失败关闭。
- 下载写入临时文件，校验完成后再原子替换目标文件。
- ZIP、TAR 和 Modpack override 解压必须限制路径、单文件大小、总大小和条目数量。
- 图标响应需要限制字节数，解码前读取尺寸并按显示尺寸采样，避免多个大图并发造成 OOM。
