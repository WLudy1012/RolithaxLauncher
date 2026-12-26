# Linux 远端客户端

Linux 客户端使用 Compose Desktop 管理远端 MSLX Daemon。Windows 使用 [WinUI 3 客户端](../windows/README.md)。

## 当前功能

- 多节点连接与切换，概览展示当前节点、实例数量和系统监控；未获取的数据会明确标记。
- 实例搜索、筛选、排序，直接打开控制台、文件或配置，提供启停、重启、备份和删除确认。
- 控制台日志、搜索、跟随、复制，以及 Enter 发送命令和上下键浏览历史。
- 远端文件浏览、文本编辑、上传下载、新建目录、重命名与删除。打开 `server.properties` 后可切换结构化编辑；自定义属性路径需手动打开。
- 实例设置表单与 JSON 编辑、插件和模组管理、用户管理与个人资料。
- 资源中心：跨 Modrinth / CurseForge（全部来源、Modrinth、CurseForge）搜索模组、插件、整合包与数据包；点击资源进入详情页查看完整介绍，加入安装清单后自动解析兼容版本、补齐必需依赖、检测冲突并展示阻断/警告，确认后经 Rolithax Daemon 插件安装（远端 CurseForge 模组需插件 v1.4.0+）；不提供手选版本。

真实 Daemon 和 Linux 系统密钥库仍需在对应环境验收。

## 运行与连接

从 [GitHub Releases](https://github.com/WLudy1012/RolithaxLauncher/releases) 下载 `RolithaxLauncher-Linux.tar.gz`，解压后运行 `RolithaxLauncher/bin/RolithaxLauncher`。归档内含配套 Java 运行时，请保留完整目录。开发版本可从 [桌面 CI](https://github.com/WLudy1012/RolithaxLauncher/actions/workflows/desktop.yml) 下载。

使用 Daemon 地址和 API Key 连接，默认使用 HTTPS。自签证书需要提供通过可信渠道取得的 SHA-256 指纹。只有明确开启明文连接时才允许 HTTP，适用于可信网络。

连接配置保存在系统用户配置目录，API Key 写入 Linux 系统密钥库。连接列表限制为 1 MiB，保存前按 UTF-8 字节数检查。密钥库不可用或配置超限时，本次连接仍可使用，原有配置不会被新内容替换。

主题和 DPI 跟随系统，窗口初始尺寸根据屏幕工作区计算。

## 自动更新

启动后自动检查最新正式版本（Beta 不参与桌面端自动更新），发现新版本时弹窗展示发布说明。确认后下载 `RolithaxLauncher-Linux.tar.gz` 到用户下载目录并校验 SHA-256；校验通过后提示文件位置并打开所在文件夹。

Linux 发行包由用户自行解压，运行中的进程不能安全替换整个安装目录，因此不自动覆盖文件：解压新归档替换原目录并重启即可完成更新。

Linux 更新弹窗目前始终允许稍后处理；`-Force` 强制更新弹窗不可关闭的语义仅在 Windows 客户端生效。下载与元数据请求会逐跳校验主机与 HTTPS，校验失败不会保留半截归档。

## 构建与测试

桌面打包使用 JDK 21。工程同时包含 Android 模块，完整构建环境还需按根 README 配置 Android SDK。

在仓库根目录执行以下命令。

```bash
./gradlew :shared:desktopTest :desktop:test
./gradlew :desktop:run
./gradlew :desktop:createDistributable
```

Linux 没有显示会话时，用 Xvfb 运行 UI 测试：

```bash
xvfb-run -a -s '-screen 0 1920x1080x24' ./gradlew :shared:desktopTest :desktop:test
```

应用输出位于 `desktop/build/compose/binaries/main/app/RolithaxLauncher`，测试报告位于 `desktop/build/reports/tests/test`。测试使用隔离配置与模拟密钥库。

## 模块边界

`shared` 负责通用模型、协议和部分远端客户端；`desktop` 负责系统窗口、界面、文件选择及凭据存储。HarmonyOS NEXT 使用单独的 ArkTS 工程和原生桥接，进度与工具链限制见 [harmony/README.md](../harmony/README.md)。
