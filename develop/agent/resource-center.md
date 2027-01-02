# 资源中心

## 产品目标

资源中心把模组、插件、整合包和数据包组织成接近购物清单的流程：先选择目标实例，浏览并点击资源进入详情页，将资源加入安装清单；**不需要也不允许手动选择版本**。用户点击安装时，才按目标实例统一解析兼容版本、递归补齐必需依赖、检测并回溯冲突，自动决定最终安装集合，最后一次性安装。

## 数据来源与镜像

- **Modrinth**：官方 v3 API 优先；官方请求失败时回退 MCIM 的 Modrinth v2 镜像（`mod.mcimirror.top/modrinth/v2`）。v2 镜像缺少 v3 新字段时兼容解析 `all_project_types`、`versions`、`categories`，并执行本地兼容性过滤。注意 v2 版本响应没有版本级 `environment`，回退路径只能依赖项目级服务端标记与版本级 `loaders`/`game_versions`；纯客户端项目仍会被项目级 `serverCompatible` 拦截。
- **CurseForge**：无需用户配置 Key。通过 MSLAPI `GET /v4/software/cf_token` 获取公共令牌（Base64，解码后仅作为 `x-api-key` 请求头发送）并缓存 12 小时（401/403 清除缓存，失败 30 秒短路）；优先走 MCIM CurseForge 镜像（`mod.mcimirror.top/curseforge/v1`），失败回退官方 `api.curseforge.com`。用户自行配置的 Key 只发送给官方 API，绝不发送给镜像；有个人 Key 时官方优先，失败后可回退公共令牌镜像。令牌只是请求头，不写入日志、错误文案或配置。项目详情在镜像 404 后继续回退官方；介绍请求只有在两条路由都明确 404（或 200 但无内容）时才视为“确认无介绍”并降级为空，5xx/网络失败/令牌异常等其他双路由失败必须抛错供详情页重试，不能显示成该来源没有介绍。
- **中文简介**：搜索/详情通过 MCIM 的 `translate/modrinth`、`translate/curseforge` 批量或单条翻译；超时或失败保留原文，不阻塞结果。
- **聚合分页**。默认并行搜索 Modrinth 与 CurseForge。每个来源按本页原始返回条数推进自己的 `offset` 或 `index`。兼容性过滤和跨页去重只改变展示数量。交替合并两边的结果，按来源与项目 ID、`slug`（缺省时按规范化名称）去重。某个来源读完后只查剩余来源。超时或请求失败保留原位置，下一页重试。全部来源读完后才显示列表结束。
- **MCIM 国内镜像来源（`mcim`）**：独立可选来源，显示名「MCIM 国内镜像」。搜索只走国内镜像接口：Modrinth v2 镜像 `mod.mcimirror.top/modrinth/v2`（支持 mod/plugin/modpack/datapack）与 CurseForge v1 镜像 `mod.mcimirror.top/curseforge/v1`（仅 mod，沿用 MSLAPI 公共令牌与缓存/401 刷新逻辑，不读取个人 Key、不请求官方搜索）。失败不回退官方搜索：全部失败报“MCIM 国内镜像不可用”；成功来源为空且另一来源失败时报“部分 MCIM 国内镜像来源不可用…”。返回项目 `providerId` 规范化为 `modrinth`/`curseforge`，详情/版本/解析/购物车/安装复用既有 canonical 链路；`mcim` 仅约束搜索，详情/解析仍按 canonical 来源既有策略（Modrinth 官方优先→镜像回退；CurseForge 镜像优先→官方回退）。`all` 仍只聚合 Modrinth + CurseForge 两个 canonical 来源（内部各自已含 MCIM 镜像回退），不额外并入 `mcim`，避免重复查询与破坏既有失败语义；Android、Linux、Windows 三端语义一致（Android 镜像专用 CF 的 401/403 只失效公共令牌缓存、下次请求刷新，shared 则在同一请求内换令牌重试一次；Android 错误前缀为“MCIM 国内镜像不可用：部分资源来源不可用…”，shared 为“部分 MCIM 国内镜像来源不可用…”）；需要只走国内接口搜索时显式选择 `mcim`。
- **下载镜像**：Android 本机安装器与 Rolithax Daemon 插件都按候选顺序尝试 `mod.mcimirror.top`（Modrinth `/data/...`、CurseForge `/files/...`）→ `v2.mirrors.mslmc.cn`（Modrinth `/resources/modrinth/...`、CurseForge `/resources/curseforge/...`）→ 原始 CDN；候选去重，逐个独立校验 HTTPS、443、无凭据和主机白名单，必须同时通过摘要与期望长度校验才采用，全部失败才报错。Modrinth CDN 与 CurseForge 官方 CDN 仍是最终回退。整合包清单中的每个 `downloads` 候选都会逐一尝试，不再只使用第一个地址。
- CurseForge 的 `gameVersions` 标签含 `Client`/`Server` 时用于判断服务端兼容性（仅 Client 为不兼容，含 Server 为兼容，都无标签按未知兼容处理）。项目级 `serverCompatible` 只是 `latestFiles` 的近似展示值：Android mediator、全部来源/单来源过滤、shared 搜索与解析器都不会据此隐藏或短路 CurseForge 项目；解析时继续加载文件列表，按每个文件的 Client/Server 标签过滤并允许回溯旧版本。Windows 列表对 CF 该近似值只标注“来源标记仅客户端（以文件标签为准）”，不当作最终结论。`releaseType` 1/2/3 映射为 release/beta/alpha；`fileDate` 作为发布时间；`downloadUrl` 为空或空白时按 fileId 构造 `edge.forgecdn.net/files/{id/1000}/{id%1000}/{fileName}`（余数不补零）。
- CurseForge 提供模组搜索、详情、版本与安装（`plugin`/`datapack` 仍只来自 Modrinth）：Android（本机/远端）使用 app 内 Provider/Repository 与共享 `ResourceResolver`，本机由 app 安装器处理；Windows 与 Linux 通过共享 KMP `ResourceCenterV2Client` 查询与解析；Daemon 侧由 Rolithax 插件（**v1.4.0+**，当前已发布 v1.4.0）校验 CurseForge 元数据、依赖、SHA-1 与环境标签，并通过上述国内镜像下载。旧版插件会拒绝 CurseForge provider，因此界面会提示更新插件。插件校验 Modrinth 元数据时同样官方 v3 优先、失败回退 MCIM v2 镜像。
- 服务端核心：MSLAPI 服务端核心接口（`mslapi:server-cores`）。
- Modrinth v3 搜索使用 `facets`：`project_types`、`game_versions`、`loaders`；整合包实际加载器使用 `mrpack_loaders`。版本查询同时传 `loader_fields` 与 `loaders`，返回后再按目标实例过滤；很多项目同时属于 `mod` 与 `plugin`，解析类型优先采用当前请求分类或 `all_project_types`。
- 浏览筛选可手动覆盖游戏版本/加载器，或恢复跟随目标实例；筛选只影响浏览。CurseForge 按加载器筛选时需要指定游戏版本，聚合搜索会对 CurseForge 项目按已有加载器/版本字段再做一次本地过滤。

## 详情页

点击列表资源进入独立详情页（非版本选择弹窗）：展示封面、名称、作者、来源、下载量、标签、简介、完整介绍（CurseForge HTML / Modrinth Markdown 会转为安全纯文本，不渲染远程 HTML）、安装目标与当前游戏版本/加载器，并可加入/移出安装清单。Android、Windows 与 Linux 都把“加入安装清单/移出清单”主操作放在详情首屏顶部（完整介绍之前），长介绍无需滚到底即可操作。Android 详情页还可更换目标实例；Windows/Linux 在资源页顶部选择目标版本与加载器。详情按需加载，失败保留已有摘要并显示重试；快速切换资源时旧请求不能覆盖当前详情；介绍加载失败不显示“暂无介绍”。

## 自动解析与安装决策

- 购物清单（Room `resource_cart`）只保存资源项目（provider + project），版本字段写占位符；不要求用户选版本。已存在的旧购物车条目在解析时同样忽略原版本，重新自动决策。
- 解析器 `ResourceResolver` 是纯 Kotlin 逻辑，通过 `ResourceCatalog` 读取项目、版本与 `versionId → projectId`：
  - 解析前先校验目标元数据：`gameVersion` 为空直接阻断；`mod`/`plugin`/`modpack` 缺少加载器也阻断（数据包不要求 loader）。不允许把空目标当通配符静默选任意版本。
  - 纯数据包根豁免 loader 后，若其必需依赖是模组/插件/整合包，依赖解析仍要求 loader；没有 loader 时阻断，不能跨加载器任意选择依赖版本。
  - 共享 `DaemonClient.installResources` 与 Windows 原生桥只在清单含非数据包时要求非空 loader；纯数据包空 loader 解析成功后可以正常提交安装（插件端同样允许）。
  - 候选筛选条件为目标 `gameVersion` + `loader` + 服务端安装（`serverOnly=true`），并复核 `serverCompatible`、兼容元数据完整性；缺少元数据或仅客户端版本不得当成兼容版本。
  - 排序：`release > beta > alpha > 未知`；同类型按 `publishedAt` 由新到旧；再按版本号自然序、id 稳定兜底。选中 beta/alpha/未知时给 WARNING。
  - 依赖：`required` 自动递归加入，`versionId` 固定约束严格生效，`versionId`-only 依赖通过反查项目；`optional`/`embedded` 不自动加入；`incompatible` 双向检查（指定 versionId 时仅同版本冲突，仅 projectId 则任意版本冲突）。
  - 冲突自动决策：采用 DFS 候选搜索与回溯；如果最新版与已选项目不兼容、固定版本互斥、依赖缺失或目标文件名冲突，会尝试旧候选；成功时说明回退选择；无法解决时返回空 entries 与至少一条带 `projectIds` 的 BLOCKING 中文原因，绝不在阻断时返回不完整安装集合。
  - 同一 provider 的重复根静默去重；跨 provider 的 slug/规范化名称重复保留先出现项并给出 INFO。必需依赖的等价资源若已在清单中（根或已分配依赖，任意 provider），直接复用该选择而不重复安装；跨 provider 的不兼容检查也按同一 slug/名称身份匹配（带固定 versionId 的约束只在同 provider 内精确比较，跨来源等价的固定版本冲突会阻断）。循环依赖复用已分配项目；设置最大项目数 100 与最大尝试步数 5000，超限安全阻断。
  - 所有根项目会在依赖分配前选定，因此两个不同来源的根可能各自把等价必需依赖排入 discovered；解析器会在入队时比较尚未分配的 pending 目标身份，命中同一 slug/规范化名称时合并为同一个待解析项目（保留先入队项，把后来的 requiredBy/同来源固定版本约束挂到该项），不会重复安装，也不会因同名文件误报冲突。pending 身份查询失败同样 fail-closed 阻断。
  - 跨来源等价身份查询失败（网络/接口错误）是 fail-closed：必需依赖无法确认等价时阻断并说明原因，不把另一来源的重复项目加入计划；不兼容依赖的等价身份读取失败也阻断，不得跳过冲突检查。
  - 目标文件名冲突只比较同一安装分类（type）的首个 primary 文件名（缺省取首个文件）的小写值；不同分类不冲突。
  - 成功时 issues 包含 INFO：自动选择的版本（如“X 自动选择版本 …”）、自动补齐的必需依赖、回退选择说明；WARNING 用于 beta/alpha 或未知发布类型。
- Android 打开清单（`reviewCart`）会自动解析并展示自动选择结果、自动补齐的依赖与问题列表；底部“安装到目标”在已解析通过后可用。点击“自动解析并安装”（或未解析时直接安装）会在安装前再次解析/使用本次解析结果。Windows 与 Linux 在清单区点击“自动解析”后展示同一解析结果，再点“确认安装”。三个平台在每次加入/移除/切换目标时都会清空旧验证结果，避免使用过期决定；Windows/Linux 在解析、提交安装或任务未终态时禁止修改清单，Windows 任务完成后清空清单，Linux 在任务未终态时阻止离开资源页以免丢失任务状态与取消入口。
- 客户端需同步的模组清单只在解析成功后展示，复制内容使用实际解析出的版本号。
- Android 本机数据包安装目录以实例根目录实际 `server.properties` 的 `level-name` 为准（缺失/空白才回退 `instance.json` 的 levelName，再回退 `world`），应用内 `server.properties` 编辑器改过存档名后也能正确落到 `<level-name>/datapacks/`。
- 安装：Android 本机由 `LocalResourceInstaller` 流式下载、校验、暂存、提交与失败回滚；远端实例由客户端把解析出的 entries（含 provider）提交给插件，保持 `gameVersion`/`loader` 与解析结果一致。插件端会重新校验版本/依赖、校验摘要与长度，全部通过才提交文件。

### 整合包写入

Android 本机安装与 MSLX 扩展都先核对文件路径、大小和摘要。每个包单独暂存，按 `overrides`、`server-overrides` 顺序叠加，仅替换重名的默认项。保留用户已经存在的配置，安装中断时回滚本次写入，恢复失败时保留可恢复副本。文件布局见 [Modrinth 整合包格式](https://support.modrinth.com/en/articles/8802351-modrinth-modpack-format-mrpack)。

## 跨平台实现

- **共享核心**：`shared/src/commonMain` 的 `ResourceResolver`（纯 Kotlin 自动解析器，Android 与桌面/Windows 共用）、`ResourceCenterV2Client`（Ktor：Modrinth/CurseForge 搜索与详情、统一去重、翻译、resolve，支持独立 `mcim` 国内镜像搜索）；`ResourceModels` 为公共模型。Android app 复用同一 `ResourceCenterV2Client` 的数据语义（Provider/镜像/Resolver 实现同源移植）。
- **Android**：资源中心页面与 `ResourceCenterViewModel` 负责搜索、详情、目标选择、清单、解析与安装；本机与远端（经插件）均支持；来源选择含 Modrinth / CurseForge / MCIM 国内镜像 / 全部来源（全部来源只聚合 Modrinth+CurseForge）。
- **Linux**：`desktop` 的 `DesktopController` + `Main.kt` 使用 `ResourceCenterV2Client`，具备搜索、详情页、清单、自动解析结果与确认安装；不再有 Modrinth 版本列表手选；来源下拉含 MCIM 国内镜像。
- **Windows** 的 MSLX 服务器列表和实例一级导航都可打开资源中心。宽窗口并排显示搜索结果和安装清单，窄窗口通过选项卡切换。按 Enter 搜索，从结果或详情加入清单。每个实例分别保存筛选条件、清单和任务。修改版本或加载器会使解析结果失效，必须重新解析才能安装。
- 新建实例时可按 Minecraft 版本查询 PaperMC 稳定构建，使用带 SHA-256 的自定义下载，或指定远端已有核心。Paper 命名为 `paper-<游戏版本>.jar`，便于 MSLX 获取原版依赖并让资源中心自动选择插件。安装完成后需要启动或重启实例，再检查控制台的加载日志。
- Windows 和 Linux 通过「加载更多资源」追加搜索结果。Windows 的 `resourceSearchPage` 首次请求省略 `offsets` 或传 `null`，后续原样回传上一页的 `nextOffsets`。空对象表示已读完。响应还包含 `projects` 和暂时不可用的来源 `unavailable`。旧接口 `resourceSearch` 保留单页数组返回值。详情、解析、安装继续使用 `resourceDetail`、`resourceResolve`、`resourceInstallResolved`。
- **Daemon 插件**：`ResourceInstallService` 接受 `provider=modrinth|curseforge`，CF 仅 mod；服务端重新读取公开元数据校验 gameVersion/loader/服务端环境/SHA-1/依赖后，按镜像候选下载。

## 缓存与刷新

Android 用 Paging 滚动加载。资源缓存数据库从版本 4 升到 5，新增 `resource_sync.sourceOffsets`。Room 在同一事务内保存各来源的位置和列表条目。单一来源仍使用 `nextOffset`。过滤或去重后整页为空且还有下一页时继续扫描。刷新失败时保留已有列表，详情页按需加载完整介绍。

Windows 可设置 `ROLITHAX_CORE_DLL_DIR` 指向包含核心 DLL 的目录，运行 `python windows/tests/resource_live_probe.py --paging-only`。该测试通过公开接口分别读取「全部来源」和「MCIM 国内镜像」的前三页模组，检查两个来源的进度、跨页去重和结果增长，无需连接真实 Daemon。

UI 必须区分以下状态：

- 首次加载中。
- 远端刷新失败但缓存可用：继续显示缓存，同时提供错误说明和重试。
- 远端还有内容但首批过滤后为空：显示继续扫描，而不是误报没有资源。
- 已确认到达末尾且为空：才显示没有匹配资源。
- 详情/解析接口失败：显示失败和重试，不把失败伪装成没有内容或没有兼容版本（解析器把接口异常转成明确的 BLOCKING 原因）。
- 自动解析中、已解析（可安装/有阻断）、安装中、安装失败均有明确状态；解析失败不能自动安装。
- 快速切换详情、目标实例或 Provider 时，旧请求不能覆盖当前状态。

## 内存与界面

Room 分页、详情按需加载、图片使用磁盘缓存，安装包和下载响应采用流式处理。列表图标限制响应体与显示尺寸；详情页描述截断到安全长度。Snackbar、错误条、空态和重试入口由稳定的 Compose 状态持有，避免重组时丢失队列或把缓存状态覆盖掉。
