# 演进记录与当前边界

本文件只保留对后续维护有帮助的阶段性决策，不记录一次性提交哈希、构建路径、凭据或本机环境信息。

## 重要演进

1. **Android 客户端基础**：从单 Daemon 控制台发展为 Kotlin + Compose 的完整实例管理应用，形成 REST、SignalR、日志、更新、免责声明和设置体系。
2. **安全基线**：加入 HTTPS 默认策略、自签 Daemon 连接、Keystore 加密、日志脱敏、下载域名和 SHA-256 校验、加密备份与路径防护。
3. **本机开服**：从早期外部进程实验转为进程内 JVM，随后增加多 Java 运行时、前台服务、统一实例目录和可选 Shizuku 子进程引擎。
4. **统一实例模型**：多 Daemon 和本机实例都由 `ServerCatalog` 聚合，`ServerRef` 成为操作寻址边界；控制台统一为远程/本地两个实现共用的 `ConsoleController`。
5. **Rolithax 品牌迁移**：包名、系统名称、插件路由和前端资源统一使用 Rolithax；旧版通过加密导出/导入迁移，不依赖旧包覆盖安装。
6. **资源中心**：首期接入 Modrinth v3 和 MSLAPI，采用 Room/Paging/Flow 缓存，支持服务端过滤、版本选择、依赖/冲突检查、本地流式安装和插件侧云端安装。
7. **CI 与发布**：GitHub Actions、CNB 和 Release notes 规则逐步统一，工作流步骤改为中文为主，缓存和镜像同步保留远端提交安全边界。
8. **界面稳定性**：Dock 提升到导航容器外部，快速点击切换加锁；暗色主题提高对比度；扫码页使用窗口 Insets；资源和设置页面补充错误、空态、重试和无障碍语义。
9. **大屏导航**：顶层导航按可用窗口宽高切换底部 Dock 与左侧导航轨；短横屏窗口优先保留底部栏，较矮导航轨收起未选中标签。
10. **毛玻璃重写**：移除按系统版本划分的伪档位与 CPU 箱式预模糊，改用 Haze（`dev.chrisbanes.haze`）对背景层做实时模糊；背景图不再限制 Android 13+；各页面卡片统一到 `MslxCard` / `GlassSurface`。DataStore 中 `glass_alpha` 与背景图路径字段保持不变，备份格式兼容。弹窗位于独立窗口，玻璃面板在其中自动降级为半透明填充。
11. **界面统一与可读性**：全站页面统一到 `MslxCard`/`GlassSurface` 卡片、`MslxSectionHeader` 分区标题与 `MslxEmptyState` 空/错误态；页面边距 16–20dp、卡片间距 12dp、卡内边距 16dp 成为默认；触控目标统一到 48dp，开关/单选改为整行可点；长文本补 `maxLines` + 省略。`StatusUi` 状态色、浅色主题 `primary/secondary/tertiary` 前景色按 WCAG AA 对比度派生（`ensureContrast`），并补齐 `MSLXShapes.extraSmall`。日志/终端等区域保持不透明自绘，不参与玻璃。
12. **资源中心分类修复与配对收尾**：Modrinth 搜索改用 `facets`，修复模组/插件分类不生效（Issue #22）；扫码配对重新兑换时携带本机已保存的同一 Daemon 的旧 API Key（`previousApiKey`），与插件端的设备替换校验配套。
13. **README 多语言**：README 提供简体中文、繁体中文和英文三份，改动功能描述时需同步三份。
14. **CNB 更新下载与元数据回退**：修复 CNB Release 链接 302 跳到 `asset.cnb.cool` 被下载域名白名单拦截导致 CNB 源静默失效的问题（`isTrustedUpdateHost` 放行 `cnb.cool` 及子域）；更新检查元数据从单点 `api.github.com` 扩展为 GitHub → CNB 回退——tag 发现走 git ref 通告，release 数据取自标签页服务端渲染的 `__NEXT_DATA__`，解析后复用原有渠道过滤与版本比较；遗留限制是 GitHub 不可达时元数据回退依赖 CNB 页面结构。
15. **分支保护与 release 分支发版**：`main` 只接受 Pull Request，日常推 `dev`，推送 `release*` 分支自动校验、构建验证、合并并发布；更新下载的域名白名单补上 CNB 重定向到的 `asset.cnb.cool`（此前 CNB 下载总在重定向后被拒，只能回退 GitHub）。
16. **1.8.1 正式版发布**：按 release 分支流程实测全链路通过——推送 `release-1.8.1` 后自动完成版本校验、构建验证、PR 合并 `main`、创建 tag `v1.8.1`、构建并发布签名资产（完整版与精简版 APK 及三个 JRE 运行时归档）、同步 `main` 与 tag 到 CNB，流程细节见 `delivery.md`。
17. **Windows 工作区重做**：参考 MSLX Desktop 和 WebPanel 的页面层级，以 Compose 独立实现侧栏、节点概览、实例卡片和实例工作区；实例计数在列表尚未成功加载时显示未知，断开非当前节点不会中断活动会话。桌面回归、150% 缩放渲染、Windows 打包和程序启动检查已通过，包含完整窗口中命令输入区的可见性检查；与真实 Daemon 的端到端交互仍待验收。
18. **分平台界面与多节点管理**：Android 使用 Material 3 底部导航和导航轨，将连接管理独立成页。实例列表保留各节点加载错误，批量停止按确认范围执行。Windows 交付切换到 .NET 10 WinUI 3，通过 C ABI 复用 Kotlin/Native Daemon 核心。HarmonyOS NEXT 增加安全连接存储、SignalR 控制台和分片文件传输。
19. **CNB 镜像下载返修**：CNB 元数据回退此前从未真正可用——响应读取用了 okio 的定长 `readUtf8(4MB)`，正文不足上限时必然抛 `EOFException`；改为预取上限 +1 后读尽，并优先使用 CNB `/-/releases/tags/<tag>` 的 JSON（约 10KB），标签页 `__NEXT_DATA__` 仅作兜底；5xx/429 改为失败关闭，页面请求上限按请求次数计。同时修正镜像摘要配对：CNB 与 GitHub 同名 APK 字节不同，GitHub 元数据路径会补查 CNB 摘要，下载候选按「URL + 自身 SHA-256」成对；重定向改为逐跳白名单校验；下载支持取消与不确定进度；强制更新不再因取消系统安装器而消失。
20. **CNB 工作流对齐**：CNB tag 流水线只由 `v*` 触发，Beta 发布为预发布且不占用 latest，正式版只有当前 tag 为最高正式 tag 时才设置 latest（重建旧 tag 不回退 latest）；附件按 `SHA256SUMS.txt` 动态收集并在上传后逐个 HEAD 校验。插件 CNB 发布固定检出 MSLX v1.7.3、补齐 Worker 压缩包与 ZIP 根目录 README，main 校验补前端类型检查/构建与 Worker 编译；GitHub 发布不再跳过 Beta 的 CNB 同步。
21. **桌面端自动更新**：Windows 客户端启动检查 GitHub → CNB 的正式版元数据，展示发布说明，下载安装包并校验 SHA-256 后以静默参数运行 Inno Setup 完成原地升级；设置页可手动检查，`-Force` 版本不可跳过。Linux 客户端自动检查并下载校验 Linux 归档到下载目录，提示解压替换（运行中的安装目录不自动覆盖）。发布构建分别通过 `-p:Version` 与 `-ProlithaxVersion` 注入版本号。
22. **CNB 桌面附件镜像**：CNB tag 流水线在 Release 创建后从 GitHub 下载 Windows/Linux 安装包，按 GitHub `SHA256SUMS.txt` 校验后上传为 CNB Release 附件；GitHub 不可达时跳过并告警，不影响 APK/JRE 发布。桌面端自动更新因此可从 CNB 完成，而不再受 GitHub 下载域限制。
23. **质量审计修复批次**：Android 的 `server.properties` 仅在真正 404 时视为缺失，读取失败保留旧值并禁用保存；实例名消毒幂等并预留目录后缀，长名称不再死循环；本机启动传播取消/异常并收尾前台服务与唤醒锁；Shizuku 增强模式退出回同步覆盖除运行期暂存目录外的全部顶层条目并检查 tar 退出码。Windows 自动更新非强制下载可取消且不会静默安装，安装器启动失败保留对话框，元数据源全部不可用时报错而非“已是最新”，当前版本保留四段 Revision；Linux 更新归一化 `-Force` 当前版本、逐跳校验主机白名单并关闭响应体。桌面连接密钥缺失时仍可删除配置、退出确认不再被传输结束自动绕过、Schema 索引损坏可恢复、实例配置在对话框内校验、用户管理加载不再被 busy 门丢弃。验证以 Android/shared 单测、desktop 单测与 Windows 构建为准；Shizuku 与真实 Daemon 端到端仍需真机复测。
24. **资源中心 CurseForge、镜像与自动决策**：参照 MSLX，CurseForge 通过 MSLAPI `v4/software/cf_token` 公共令牌与 MCIM 镜像接入，无用户 Key 也可检索；个人 Key 只发官方 API。Modrinth 官方 v3 失败回退 MCIM v2；搜索/详情接入 MCIM 中文摘要；下载候选统一为 MCIM → MSLMC 镜像 → 原始 CDN，逐候选校验主机、摘要与长度。默认“全部来源”并行聚合 Modrinth/CurseForge，按 slug/名称去重并交替合并。资源列表点击进入详情页，不再弹版本选择；购物清单只保存项目，统一下载前由纯 Kotlin `ResourceResolver` 解析：release 优先且发布时间新优先、递归补齐必需依赖、尊重固定版本、双向不兼容检查、同分类文件名冲突检测与 DFS 回溯；无解时返回空集和中文阻断原因，并在清单中展示自动选择/补齐/回退说明。CurseForge 当前支持模组与本机安装；云端 Daemon 安装仍由插件支持 Modrinth。真实网络冒烟验证了 MSLAPI 令牌 + MCIM CurseForge 搜索/详情/版本/自动解析 Lithium，及 Modrinth 镜像搜索/详情/版本；Android 模拟器实测“全部来源”合并列表、Fabric API 与 CurseForge Lithium 详情→清单自动解析→镜像下载校验→安装到本机实例成功。本轮同时修复更新下载取消竞态（唯一文件/任务代际）、服务端核心下载域名白名单、重置 API Key 的失效警告。审查后补修：详情合并保留列表分类（多类型 plugin 不再被当 mod 装进 mods/）、空 gameVersion/loader 不再当通配符（解析前阻断）、CurseForge fileId 直链余数不补零、跨 provider 依赖等价复用与不兼容匹配、slug 持久化（Room v4）、解析中清单变化复位状态、CF 与清单版本可读展示。
25. **资源中心跨平台复核整改**：第 24 条中“仅 Android 本机/插件仅 Modrinth”的边界已解除。共享 `ResourceResolver` 移入 `shared/commonMain`，新增 `ResourceCenterV2Client`（Ktor：Modrinth 官方 v3→MCIM v2 镜像、CurseForge MSLAPI 公共令牌+MCIM 镜像→官方、聚合去重、详情、翻译与 resolve）；Linux Compose `DesktopController`/`Main.kt` 与 Windows 原生桥 + `ServerResources.cs` 完成来源选择、详情页、清单、自动解析与确认安装，移除手选版本/逐版本检查依赖旧流程。Rolithax 插件 v1.4.0（本地 `codex/remote-resource-v2`）支持远端 `provider=curseforge`（仅 mod）安装与依赖/环境/SHA-1 校验，对 CF 与 Modrinth 文件及整合包 manifest 全部 downloads 走 MCIM→MSLMC→原始 CDN 候选；Android 移除 CurseForge 仅本机限制，远端实例可提交 CF 模组。Android 数据包安装目录改为读取实例根实际 `server.properties` 的 `level-name`（缺失才回退 instance.json/world）。三份 README 同步修订。新增 shared 29、app 7、desktop 19（逻辑+Compose 渲染）测试与 Windows v2 bridge 离线/真实网络探针；最终构建实测模拟器 Fabric API、CF Lithium 与 Terralith（自动补齐 Lithostitched/Fabric API，落到自定义 `qa_custom_world/datapacks`）。复核后补修：Windows 任务完成清空清单、解析/安装期间锁定清单增删与目标切换并补齐四类资源/serverOnly；Linux 活动任务阻止离开资源页、插件服默认插件分类；插件增加空目标守卫、跨 provider 身份匹配（修复 Fabric API 等跨来源依赖复用被单来源校验拒绝的远端阻断）、跨来源固定版本/不兼容严格处理与数据包 level-name 解析（`47e87c4`、`a1dd76d`，218 测试通过）。
26. **资源中心自动决策与回退复核整改**：CurseForge 项目详情/介绍在 MCIM 镜像 404 时继续用同一公共令牌回退官方 API（Android 与 shared 一致）；两条路由都失败时详情页抛错重试，不再把 null 静默降级成“没有更多介绍”。CurseForge 项目级 `serverCompatible` 仅作搜索辅助近似值：Android mediator、shared 搜索与解析器都不据此隐藏/短路 CF 项目，继续加载文件并按文件级 Client/Server 标签过滤与回溯。跨来源等价身份查询失败改为 fail-closed（必需依赖与不兼容均产生 BLOCKING），不再 fail-open 漏检或重复加入。Windows/Linux 纯数据包允许无 loader（数据包若带模组必需依赖且目标无 loader 仍阻断），共享 `DaemonClient.installResources` 与 Windows 原生桥同步允许纯数据包空 loader 提交；Windows 清单按钮改为“自动解析”与行为一致。新增/更新测试：Android CF 22、跨来源解析 7、Android 过滤策略 2、shared V2 Client 17（含镜像 404→官方 200、CF serverOnly）、DaemonClient 空 loader 安装守卫。
27. **资源详情错误与主操作复核整改**：CurseForge 介绍的双路由失败精确区分：只有两条路由都明确 404（或 200 无内容）才降级为空介绍；5xx、网络失败、令牌异常等其他失败在 Android/shared 均向上抛错，详情页显示失败与重试，不再显示“暂无介绍”。Android 详情页把“加入安装清单/从安装清单移除”主操作移到首屏顶部（标题与摘要之后、自动决策/完整介绍之前），长介绍无需滚到底；Windows/Linux 原已在顶部。补 Android CF 介绍双路由 503 抛错/双 404 降级测试，shared 对应两项测试；更新模拟器最终截图。
28. **插件发布与镜像/失败语义复核整改**：Rolithax 插件 v1.4.0 正式发布（GitHub + CNB；DLL/ZIP 与四平台 Worker），README 当前发布与 CurseForge/镜像功能同步；插件 Modrinth 安装元数据改为官方 v3 优先、失败回退 MCIM v2 镜像（主机/路径白名单限定），补镜像端到端安装测试。Android CF 介绍用显式成功包装区分“200 data=null 确认无介绍”与失败（不再误报未配置 Key），补空内容测试。Android 与 shared 聚合搜索在“一个来源失败、另一个成功但为空”时抛“部分资源来源不可用”供 UI 报错重试，补双向测试。修正 Android 适配说明、Windows CF 近似标签与 resource-center 文档；Android 列表/详情不再把 CF 近似值标为“仅客户端”。
29. **跨来源 pending 依赖去重复核整改**：两个不同来源的根各自声明等价必需依赖（如 Modrinth 根→Modrinth Fabric API，CurseForge 根→CurseForge Fabric API）时，依赖在根全部选定后才分配；`applyRequiredDependency` 现将尚未分配的 pending 目标按 slug/规范化名称身份合并，保留先入队项并合并 requiredBy/同来源固定版本约束，避免重复条目与同名文件名误报冲突。新增两项回归测试覆盖同文件名（同/反根顺序）与不同文件名场景；修复前同文件名场景复现为 BLOCKING“多个资源将写入同一文件：mods/fabric-api.jar”，修复后计划仅保留一个依赖条目。验证 app 243 / shared 84 / desktop 52。
30. **MCIM 国内镜像独立 provider**：Android、Linux/Windows 资源中心新增可选来源 `mcim`（“MCIM 国内镜像”）；搜索只走 MCIM 的 Modrinth v2 镜像（mod/plugin/modpack/datapack）与 CurseForge v1 镜像（仅 mod，复用 MSLAPI 公共令牌），失败不回退官方搜索；结果 `providerId` 规范化为 `modrinth`/`curseforge`，详情/版本/解析/购物车/安装复用 canonical 链路。`all` 三端仍只聚合 Modrinth+CurseForge（内部已含镜像回退），不额外并入 mcim。修复 Android 镜像 API 双 OkHttp Cache 共用目录（canonical 与 mcim 共享同一镜像 API 实例）。补 shared 7、desktop 4、Android 相关测试；验证 shared 101/101、desktop 56/56、Android 定向 54/54。

31. **项目审计与修复**。Android 增加设置读取重试、按需通知授权、逐地址证书确认和多账号续配选择，协调本机实例操作并保护备份与下载。Windows、Linux 修复更新下载与状态隔离问题。鸿蒙控制台批量刷新，下载落盘后复核。跨仓库测试记录和待验收范围见[审计报告](audit-2026-12.md)。

## 当前实现依据

- 当前代码使用 `com.wludy.rolithax.launcher` 和系统显示名 `Rolithax Launcher`。
- 当前插件路由使用 `mslx-plugin-rolithax`；旧的第三方 Android 整合插件路由不应重新引入。
- Rolithax 插件中心移至 WebPanel 一级菜单；插件支持按功能开关扩展 API，实例图标支持 Media Scoped Token，最低 Daemon 版本为 1.7.3。
- 代码、资源和 Native 库已完成 Rolithax 命名（`RolithaxUi`、`DaemonApi`、`librolithaxvm.so` 等）。保留的 `mslx`/`MSLX` 标识均为外部契约或兼容读取：插件路由、`mslxp1:` 配对前缀、`MSLX://` 协议 URI、Keystore 别名、CI 变量 `MSLX_MAVEN_*`，以及导入时仍接受的旧备份魔数 `MSLX-BACKUP`（新备份使用 `RLTX-BACKUP` 和 `.rlxb`）。
- 当前本机引擎包含进程内 JVM 和 Shizuku 增强模式，运行时、实例和资源安装均以当前源码为准。
- Android、Windows 与 Linux 资源中心默认聚合 Modrinth 与 CurseForge 模组并去重，支持 MSLAPI 核心接口；另提供独立的“MCIM 国内镜像”来源（只走国内接口搜索，结果归源到 canonical 提供者）。详情页无手动版本选择，安装前由共享 `ResourceResolver` 自动解析与回溯。Modrinth 官方 v3 与 MCIM v2 镜像、CurseForge 公共令牌/MCIM 镜像、MCIM/MSLMC 下载镜像与官方回退均已接入；公开令牌不落盘、不记日志，个人 Key 只发官方 API。远端 CurseForge 安装需要 Rolithax Daemon 插件 v1.4.0+。
- Android 与 Windows 的连接选择器并列提供 MSLX Daemon、MCSL Future、MCSManager 10 和 Pterodactyl。三种第三方面板共用协议适配，支持实例列表、电源和原始控制台。 [设置与验证范围](remote-panels.md)
- Windows 工作区使用 WinUI 3 的 Fluent 控件、系统主题和 DPI 缩放。控制台、文件、设置和插件从同一个实例工作区进入，远端操作保留节点和实例身份。
- Android 与 WinUI 3 提供独立的 Schema 插件中心。SDK 3 增加本地缓存的媒体、原生组合控件、版本预检、MCDR 文件动作和 Worker 预设任务。插件按实例绑定和授权，已有 SDK 1、2 包仍可导入。 [格式与授权](rolithax-schema.md)
- 桌面实例设置提供结构化表单与 JSON 编辑；远端文件管理提供创建目录、重命名和删除操作，其中目录删除会递归执行。
- Linux Compose 客户端打开名为 `server.properties` 的文件后提供结构化属性编辑与文本模式。结构化模式展示已有的已知非续行字段，自定义属性文件路径需要手动打开。
- 当前版本号、构建号、依赖和发布资产以 Gradle 配置与工作流运行结果为准，不在本文件固定写死。

## 仍需外部验收的边界

- Android 真机上的扫码与粘贴配对、状态栏、公共存储、前台服务、唤醒锁、热点和防火墙权限。
- 平板和横屏设备上的导航轨切换、短窗口布局与真实触控行为。
- 毛玻璃实时模糊在不同 GPU 上的帧率与发热，以及 API 31 及以下设备的降级外观。
- 不同设备上的进程内 JVM、Java 运行时、Shizuku、多实例和服务端核心兼容性。
- GitHub Actions、CNB 镜像同步、Release 资产下载和 Issue 自动评审的远端端到端结果。
- 更新元数据 CNB 回退的真实网络路径：GitHub 不可达时的回退触发、弱网下 JSON/标签页解析、CNB 页面结构变化时的失败关闭行为（本地测试覆盖解析、摘要配对与回退逻辑，真实断网/弱网仍需真机复测）。
- 跨设备加密备份恢复、旧版本迁移、异常中断后的临时文件清理。
- MSLAPI、Modrinth 和插件服务端返回数据的真实兼容性；本地编译不能替代接口实测。
- 三种第三方面板的真实部署连接、实例管理与控制台；CurseForge 公共令牌/MCIM 镜像与镜像下载已在模拟器和真实网络验证，真机网络环境仍需复测。 [第三方面板](remote-panels.md) [资源中心](resource-center.md)
- Windows 和 Linux 桌面与真实 Daemon 的连接、实例控制、文件与属性编辑、系统密钥库存取及窗口交互仍需在对应平台和服务端环境进行端到端验收。资源中心方面，Windows 原生桥与共享客户端已通过真实网络探针（Modrinth/CurseForge 搜索、详情、自动解析）；Linux Compose 通过逻辑与渲染测试；桌面端经真实 Daemon + 插件 v1.4.0 的端到端文件落盘仍待对应平台验收。
- Schema 3 的真实 MCDR 部署、视频播放和 Worker 独立低权限账户部署仍需运行验证。
- HarmonyOS NEXT 已验证 ARM64 领域库与 N-API 桥交叉链接，HAP 打包、设备安装和真实 Daemon 交互仍需华为 SDK 与设备环境。

这些边界应在有设备或远端运行证据后更新，不能用“本地构建成功”替代真实验收结论。
