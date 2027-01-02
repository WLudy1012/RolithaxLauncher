<div align="center">

<img src="./app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" alt="Rolithax Launcher" width="96">

# Rolithax Launcher

**Android 本机开服，Windows、Linux 和 HarmonyOS NEXT 远端管理。**

[![License: AGPL v3](https://img.shields.io/badge/License-AGPL%20v3-blue.svg)](LICENSE)
[![Android CI](https://github.com/WLudy1012/RolithaxLauncher/actions/workflows/android.yml/badge.svg)](https://github.com/WLudy1012/RolithaxLauncher/actions/workflows/android.yml)
[![Desktop CI](https://github.com/WLudy1012/RolithaxLauncher/actions/workflows/desktop.yml/badge.svg?branch=dev)](https://github.com/WLudy1012/RolithaxLauncher/actions/workflows/desktop.yml)
[![Release](https://img.shields.io/github/v/release/WLudy1012/RolithaxLauncher?include_prereleases&label=release)](https://github.com/WLudy1012/RolithaxLauncher/releases)
![Android 7.0+](https://img.shields.io/badge/Android-7.0%2B-3DDC84)

**简体中文** · [繁體中文](README.zh-TW.md) · [English](README.en.md)

</div>

Rolithax Launcher 是 [MSLX Daemon](https://github.com/MSLTeam/MSLX) 的独立第三方客户端。Android 用 Material 3 Compose 管理本机和远端实例。Windows 用 .NET 10 与 WinUI 3，Linux 用 Compose Desktop，HarmonyOS NEXT 用 ArkTS。各平台按工具链能力复用 Kotlin Multiplatform 的远端业务和公共模型。

> 本应用与 MSLTeam 没有任何隶属或关联关系，使用前请阅读[免责声明](#免责声明)。
> 包名 `com.wludy.rolithax.launcher`。更换包名与签名后，旧版需全新安装，旧数据通过应用内加密导出/导入迁移。

本应用集成 MSLAPI 下载服务：**本服务由MSL开服器提供**。<a href="https://mslmc.cn"><img src="./app/src/main/res/drawable-nodpi/msl_logo.png" alt="MSL 开服器 Logo" width="32"></a> [mslmc.cn](https://mslmc.cn)

## 下载

请在 [GitHub Releases](https://github.com/WLudy1012/RolithaxLauncher/releases) 选择平台对应的附件。Android APK 也可从 [CNB 镜像](https://cnb.cool/WLudy/RolithaxLauncher/-/releases) 下载。

| 包 | 说明 |
| --- | --- |
| `RolithaxLauncher.apk` | Android 安装包。首次本机开服时按需下载 JRE |
| `RolithaxLauncher-Windows-x64-Setup.exe` | Windows x64 离线安装程序，包含配套运行时 |
| `RolithaxLauncher-Linux.tar.gz` | Linux x64 应用归档，解压后运行 `RolithaxLauncher/bin/RolithaxLauncher` |

Android APK 支持 v2 和 v3 签名。应用内可以检查并安装更新，见[更新与版本](#更新与版本)。

## 平台与迁移范围

| 平台 | 当前范围 | 验证边界 |
| --- | --- | --- |
| Android | 远端管理、本机开服与资源中心 | 保留现有能力，部分远端调用已接入共享层 |
| [Windows](windows/README.md) | 多 Daemon、实例启停、控制台、文件、配置、插件、资源中心与用户管理 | x64，通过 C ABI 复用 Kotlin/Native 客户端 |
| [Linux](desktop/README.md) | 多 Daemon、实例控制、控制台、文件、配置、资源中心与用户管理 | x64，Compose Desktop |
| [HarmonyOS NEXT](harmony/README.md) | 保存多个 Daemon、查找和控制实例、控制台及文件管理 | 原生 ARM64 工程，HAP 与真机验收待验证 |

Windows 工作区参考 MSLX 的管理页面层级，用 WinUI 3 独立实现。下方功能说明主要描述 Android 端，资源中心同时覆盖 Windows 与 Linux 远端实例。

桌面开发包可在 [桌面持续集成](https://github.com/WLudy1012/RolithaxLauncher/actions/workflows/desktop.yml) 的成功运行中下载。

## 功能

**连接与管理**
- 同时保存多台 Daemon，所有入口按**实例**寻址，本机实例与各 Daemon 的实例合并在同一个列表里。
- Android 和 Windows 的「添加连接」提供 MSLX Daemon、MCSL Future、MCSManager 10 和 Pterodactyl。选择面板后，可查看实例状态与日志、发送命令并控制电源。 [设置与功能范围](develop/agent/remote-panels.md)
- MSLX 支持手动填写地址和 API Key，也可粘贴 Rolithax 中心生成的配对原文。Android 还可扫码配对。 [Rolithax Daemon 插件](https://github.com/WLudy1012/Rolithax-MSLX-plugin)
- 启动、停止、重启、强制结束、备份；未同意 EULA 时自动引导。实例可置顶，删除需二次确认。

**控制台**
- SignalR 实时日志，增量解析 ANSI 颜色与样式；发送命令、自动滚动、一键回到最新。
- 远程与本机实例共用同一套控制台界面。
- Android 和 Windows 提供 **Rolithax Schema**。C++ 引擎将实时日志转成原生任务面板，支持 XML 布局、YAML 规则、受限 Lua 以及图片和视频。插件中心可浏览自定义 Git 插件源、完整安装插件和导入 ZIP。 [官方插件源](https://github.com/WLudy1012/rolithax-schema-plugins) [插件 SDK 和 CLI](https://github.com/WLudy1012/rolithax-console-sdk) [模板](https://github.com/WLudy1012/rolithax-console-plugin-template)
- 在实例上启用插件时可检查所需组件版本，并单独授权每项命令或文件动作。配合 MSLX 扩展，可访问 MCDR 实例文件及请求管理员预设的宿主机任务。 [格式、授权与兼容范围](develop/agent/rolithax-schema.md)

**创建与资源中心**
- Windows 连接 MSLX 后，可在“新建服务器”中填写 Minecraft 版本，由 Daemon 下载并校验 Paper 稳定版。也可指定下载地址和 SHA-256，或使用远端目录中已有的核心。
- 从 Windows 服务器列表或实例页打开“资源中心”。例如在 Paper 实例中依次搜索 Chunky 和 LuckPerms，加入同一清单，点击“自动解析”并确认安装。启动或重启后，在日志中确认插件加载，再到 Schema 中启用对应面板。
- 创建向导覆盖基本信息、服务端核心、Java 环境、资源配置与确认，支持在线核心库、远程下载、本地上传和整合包。
- 资源中心整合 Modrinth（模组、插件、整合包、数据包）与 CurseForge（模组），支持 Android（本机/远端）、Windows 与 Linux 远端实例（远端 CurseForge 需 Rolithax Daemon 插件 v1.4.0+），默认“全部来源”并行检索并按 slug 去重；另有独立来源「MCIM 国内镜像」，搜索只走 MCIM 接口（Modrinth v2 镜像支持模组/插件/整合包/数据包，CurseForge v1 镜像仅模组），结果归源到 Modrinth/CurseForge 并复用同一详情、解析与安装链路。Modrinth API 官方优先、失败回退 MCIM 镜像；CurseForge 由 MSLAPI 公共令牌经 MCIM 镜像优先并回退官方；下载统一优先 MCIM/MSLMC 镜像再回退原始 CDN，逐候选校验主机、摘要与长度。
- 点击资源进入详情页查看介绍；无需手动选版本。Android、Windows 与 Linux 共用同一套自动解析规则：统一安装时自动解析兼容版本、递归补齐必需依赖、检测不兼容与文件名冲突并回溯决策，无法解决时停止并说明原因。 [资源中心说明](develop/agent/resource-center.md)

**本机开服**
- 不依赖 Daemon、Termux 或 proot，在手机上直接运行 Minecraft Java 服务端，详见[本机开服](#本机开服)。

**设置与安全**
- 文件管理、插件与模组管理、`server.properties` 编辑、加密备份与迁移。
- 毛玻璃界面、动态取色与自定义背景；暗色主题；横屏与平板使用侧边导航。
- 运行日志可查看、复制、导出，自动脱敏；崩溃后可一键提交 Issue。

## 快速开始

**连接远程 Daemon**

1. 在电脑上启动 MSLX Daemon，准备好它的地址与 API Key。
2. 在 Android 打开「连接」，点右上角的加号并选择 MSLX Daemon。用「手动连接」填写地址和 API Key，或在「插件配对」里扫码或粘贴配对原文。
3. 进入实例列表，点任意实例即可查看日志、发送命令、启停。

**直接在手机上开服**

1. 在「概览」或「实例」点「新建实例」，目标选「本机」。
2. 选择服务端核心与版本，完成向导；首次使用会按需安装 Java 运行时。
3. 启动实例，在控制台里和平常一样操作。

## 本机开服

实例目录有两种放法，目录名在两个位置之间全局唯一：

- **公共目录**（默认）：`/storage/emulated/0/MSLX/servers/<实例名>`，可用文件管理器直接放核心、模组和备份。需要 Android 11+ 的「所有文件访问」权限；未授权时不会阻断开服，会自动改建到私有目录并提示。
- **应用私有目录**：`files/mslx/servers/<实例名>`，无需授权，只能通过 App 内的文件管理读写。

两种引擎：

| 引擎 | 原理 | 限制 |
| --- | --- | --- |
| 基线（进程内 JVM） | NDK `dlopen libjvm.so` 并创建 JVM，无需任何授权 | 一个进程只能创建一个 JVM，停止后需完全退出 App 才能再启动 |
| 增强（Shizuku） | 以 shell 权限启动真正的 `java` 子进程 | 需要 Shizuku 授权；支持多实例并发、原地重启与跨 Java 版本，未授权时自动回退到基线 |

Java 运行时可在设置里安装多个并按实例选择，启动前会做版本守卫（运行时低于核心要求时直接拦下并给出建议）：

| 游戏版本 | 建议运行时 |
| --- | --- |
| 1.16 及以下 | Java 8 |
| 1.17 – 1.20.4 | Java 17 |
| 1.20.5+ | Java 21 |
| 26.x+ | Java 25 |

Android 运行时来自本仓库的 [`runtimes/android`](runtimes/android)。应用优先使用 CNB 镜像，失败后改用 GitHub 源码下载，安装前校验 SHA-256。开启通知后，可从常驻通知停止本机服务端。通知授权入口位于「概览 → 开服动态」。

## 安全

- 默认强制 HTTPS：未带协议的地址自动补 `https://`，明文 `http://` 默认升级为 HTTPS；只有在连接页明确允许并确认风险后才保留明文，且仅限可信内网。
- Android 连接自签证书的 Daemon 时，请先向管理员核对 SHA-256 指纹。旧连接升级后首次验证失败，或服务端更换证书时，请编辑连接重新核对。MSLAPI、GitHub 等公共服务仍使用系统信任链。
- Android 和 Windows 更改已保存连接的目标地址时，会先确认是否向新地址发送原凭据。切换同一主机上的不同代理路径也会检查。
- 首次设置读取失败时，可以保留原文件并重试。Android 的连接内容暂时无法解密时，请先在连接页重试，避免误清空。
- API Key 使用 Android Keystore AES-GCM 加密存储，不随系统备份；应用内导出/导入使用独立的口令加密归档，不导出 Keystore 密钥。
- 下载一律流式处理并校验摘要，解压限制路径、单文件大小、总大小与条目数；运行中的实例禁止删除或迁移。
- 日志只记录脱敏后的信息，不含地址、路径、Token 与 API Key。

## 更新与版本

- **稳定版**：tag 无后缀（如 `v1.8.0`）。**测试版**：tag 带 `-Beta`。**强制更新**：tag 带 `-Force`，客户端不可跳过。
- 设置页的「更新渠道」默认为稳定版；测试渠道同时接收稳定版与 Beta。更新在应用内下载并校验后交给系统安装器。
- 更新优先从 CNB 镜像下载，失败时回退 GitHub Releases。
- 版本按数字逐段比较，正式版的版本号必须高于已发布的同号 Beta，否则 Beta 用户不会收到它。

## 构建

要求：JDK 17+、Android SDK Platform 35、NDK 28.2.13676358。

```bash
./gradlew :app:compileDebugKotlin     # 编译检查
./gradlew :app:testDebugUnitTest      # 单元测试
./gradlew assembleDebug               # Debug APK
./gradlew assembleRelease             # 签名 Release，需要 keystore.properties
```

首次同步需要联网。国内网络可设置 `MSLX_MAVEN_GOOGLE_MIRROR` 与 `MSLX_MAVEN_CENTRAL_MIRROR` 使用镜像仓库。
在 Windows 上，`pack-release.ps1` 可构建并验证发布 APK，产物位于 `build/dist/RolithaxLauncher.apk`。签名配置见 [交付文档](develop/agent/delivery.md#签名配置)。`LD_PRELOAD` 垫片用 `build-shim.ps1` 重编。

Linux 桌面打包使用 JDK 21，无显示会话时通过 Xvfb 运行 UI 测试。Windows 原生构建需要 .NET 10 与 Kotlin/Native，见 [Windows 构建说明](windows/README.md)。

```bash
./gradlew :shared:desktopTest :desktop:test
./gradlew :desktop:createDistributable
```

Windows/Linux 工作流会分别上传包含运行时的应用压缩包。HarmonyOS 的工具链与验证边界见 [鸿蒙构建说明](harmony/README.md)。

## 项目结构

多平台模块包括 Android 的 `app`、KMP 远端核心 `shared`、Windows 的 `windows`、Linux 的 `desktop` 和 HarmonyOS NEXT 的 `harmony`。

```text
app/src/main/java/com/wludy/rolithax/launcher/
├── RolithaxApplication.kt   Application 与依赖容器
├── MainActivity.kt          单 Activity、免责门控、更新与崩溃入口
├── localengine/             NativeVm 与 JNI 声明
├── data/
│   ├── remote/              Retrofit、SignalR、网络客户端
│   ├── localengine/         本机实例、JRE、引擎、保活
│   ├── resources/           资源 Provider、Room、Paging、安装
│   └── ...                  仓库、设置、加密、备份、日志
└── ui/                      home / instances / console / create / servers / settings / ...
app/src/main/cpp/            进程内 JVM 的 Native 桥接
```

架构、接口契约、安全约束与发布流程见 [`develop/agent/`](develop/agent/README.md)。

## 相关仓库

- Daemon 扩展提供配对、实例图标、资源远端直装，以及 Schema 所需的 MCDR 目录识别、版本检查和宿主机任务接口。 [Rolithax-MSLX-plugin](https://github.com/WLudy1012/Rolithax-MSLX-plugin)
- [RolithaxLauncher-website](https://github.com/WLudy1012/RolithaxLauncher-website)：项目官网与下载页。

## 反馈

在 [Issues](https://github.com/WLudy1012/RolithaxLauncher/issues) 提交问题，请附上版本号与脱敏后的日志（设置 → 运行日志）。崩溃后应用会提示一键提交。

## 开源协议

基于 [GNU AGPL-3.0](LICENSE) 开源，与上游 [MSLX](https://github.com/MSLTeam/MSLX) 一致。Copyright (C) 2026 WLudy1012。
第三方组件与运行时的许可见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)，应用内「设置 → 关于 → 合规与许可」可离线查看。

## 免责声明

本应用是**独立第三方应用**，与 MSLTeam 不存在任何责任、关联、代理或隶属关系。管理服务器实例可能涉及数据修改、文件读写与进程启停，公共目录授权与 Shizuku（shell 级）授权均属高权限，由此产生的一切后果由使用者自行承担。完整声明见 [DISCLAIMER.txt](DISCLAIMER.txt)，首次启动时需阅读并同意。
