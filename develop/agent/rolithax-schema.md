# Rolithax Schema

Rolithax Schema 将实时日志转换为原生控件。插件使用 JSON 描述元数据，使用 XML 定义界面，通过 YAML 或受限的 Lua 从日志提取状态。用户确认后，客户端通过当前实例执行已授权的动作。

## 引擎与宿主

`native/schema` 用 C++17 解析插件、维护日志状态与证据，并校验动作与授权；其 ABI、操作和运行时能力以 [`native/schema/contract.md`](../../native/schema/contract.md) 为准。

- Android 通过 JNI 传递 UTF-8 字节数组，使用现有 NDK 构建。实例退出时销毁会话。
- Windows 的 Kotlin/Native 核心通过 C ABI 调用同目录的 `rolithax_schema.dll`；WinUI 3 负责布局、输入和命令确认。
- JVM 桌面使用 JNA。Linux 分发包包含原生库；该宿主的界面能力仍以其已有实现为准。

Android 和 Windows 支持 `sdkVersion` 1–3。SDK 2 增加多参数命令与 Lua；SDK 3 增加媒体、组合控件、`actions` 与 `preflight`。**插件格式的唯一规范在** [Rolithax Schema 格式规范](https://github.com/WLudy1012/rolithax-console-sdk/blob/main/spec/format.md)（版本矩阵、字段、控件、规则、命令与限额），本文件只记录宿主行为。

Lua 回调可根据日志、版本检查和动作结果更新面板字段；脚本受文件、网络与进程隔离及内存/执行预算限制。失败的热加载保留正在使用的插件；包切换后须重新确认待执行动作。

## 插件中心

Android 从「概览 → Schema 插件」进入，Windows 从导航栏的「插件中心」进入。可以查看已安装的插件、浏览目录、添加自定义源或导入本地 ZIP。安装后打开实例控制台的「Rolithax Schema」，选择插件并逐项授权。绑定按实例保存，更新包后需要重新授权。

Windows 在每个连接和实例下分别保存各个插件包的授权，并记住上次选中的面板。切到内置面板会停用当前插件，保留它的授权。要撤销操作权限，请在插件面板选择「管理授权」，取消勾选后保存。「全部取消」并保存可将该面板设为只读。卸载插件或更换包内容时会清除该包的授权。

每个面板独立保留输入和滚动位置。切换到命令行再返回时仍可继续编辑，退出实例后会清空草稿和滚动位置。切回面板时，解析器会用近期日志重建状态。长时间未操作时可以点击面板里的查询按钮更新数据。

默认源是 [rolithax-schema-plugins](https://github.com/WLudy1012/rolithax-schema-plugins)。自定义源接受公开的 GitHub 或 GitLab 仓库主页，以及可直接下载的 HTTPS `README.md`。仓库源按固定提交读取 README；自托管目录按声明的大小和摘要校验。目录 V1/V2 共存、文件/预构建包、媒体与预算规则见 [插件源规范](https://github.com/WLudy1012/rolithax-console-sdk/blob/main/spec/repository.md)；客户端优先 V2，`source-index` 会校验并更新 README 中所有现存围栏。

## 实例权限与版本检查

声明 `preflight` 的插件在启用时检查版本。MSLX 扩展读取 Minecraft 插件、模组或 MCDR 插件的文件元数据，并按清单要求比较精确版本。组件缺失或版本不匹配时阻止启用；无法确认版本（unknown）时，用户可选择继续/取消，或由管理员为该组件和实例登记只读版本查询后按提示确认。

`preflight` 的组件版本检查与 `sdkVersion` 格式兼容性检查是两件事：后者在 manifest 中已知，宿主按支持的 1–3 范围决定是否允许启用。

控制台命令、文件动作和宿主机任务分别按动作授权，执行前再确认目标。文件动作通过 Daemon 的实例文件 API，按清单指定的 root 目录定位；MCDR 适配用于 MSLX 管理的实例，支持 MCDR 配置目录、插件目录及 Minecraft 工作目录。MSLX 扩展提供目录映射。第三方面板提供原始控制台和电源控制。 [面板支持范围](remote-panels.md)

宿主机任务需要在 Daemon 侧部署 Worker，并由管理员在 Rolithax 中心启用。Worker 按任务 ID、用户和实例核对权限，用独立的低权限账户执行预设程序和固定参数。部署步骤见 MSLX 扩展仓库的 `Rolithax.Schema.Worker/README.md`。 [Rolithax MSLX 扩展](https://github.com/WLudy1012/Rolithax-MSLX-plugin)

## SDK 和模板

SDK 0.1.0 的 Rust CLI 是发行入口，也是命令语义的唯一实现：`init`、`check`（`validate` 为兼容别名）、`replay`、`test`、`test-actions`、`bench`、`pack`、`source-index`、`fetch`、`doctor`。校验/回放/打包与客户端共用 C++ 引擎。Python 模块仅保留兼容导入 API，命令同样委托 Rust CLI。SDK 仓库也包含插件开发 Agent skill。 [SDK](https://github.com/WLudy1012/rolithax-console-sdk) [模板](https://github.com/WLudy1012/rolithax-console-plugin-template)

## 验证与兼容范围

Paper、LuckPerms 5.4/5.5 和 Chunky 1.4/1.5 的解析覆盖对应日志样本。Chunky 的暂停和继续按世界执行，进度查询读取上游返回的任务。

本地检查包括 CTest、共享解析回归、SDK YAML/Lua 回放与动作断言、Android APK 和 Windows C ABI。界面使用本机模拟 Daemon 验收。真实 MCDR 部署和独立 Worker 账户仍需实机验收。

构建入口：`:shared:buildSchemaNative`、`:shared:testSchemaNative`、`:shared:desktopTest`。Windows 发布必须同时传入 `RolithaxCorePath` 和 `RolithaxSchemaPath`。Android 与桌面 CI 检查原生库存在，不能只打包宿主代码。
