<div align="center">

<img src="./app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" alt="Rolithax Launcher" width="96">

# Rolithax Launcher

**Android local hosting and remote management on Windows, Linux, and HarmonyOS NEXT.**

[![License: AGPL v3](https://img.shields.io/badge/License-AGPL%20v3-blue.svg)](LICENSE)
[![Android CI](https://github.com/WLudy1012/RolithaxLauncher/actions/workflows/android.yml/badge.svg)](https://github.com/WLudy1012/RolithaxLauncher/actions/workflows/android.yml)
[![Desktop CI](https://github.com/WLudy1012/RolithaxLauncher/actions/workflows/desktop.yml/badge.svg?branch=dev)](https://github.com/WLudy1012/RolithaxLauncher/actions/workflows/desktop.yml)
[![Release](https://img.shields.io/github/v/release/WLudy1012/RolithaxLauncher?include_prereleases&label=release)](https://github.com/WLudy1012/RolithaxLauncher/releases)
![Android 7.0+](https://img.shields.io/badge/Android-7.0%2B-3DDC84)

[简体中文](README.md) · [繁體中文](README.zh-TW.md) · **English**

</div>

Rolithax Launcher is an independent, third-party client for [MSLX Daemon](https://github.com/MSLTeam/MSLX). Android uses Material 3 Compose for local and remote instances. Windows uses .NET 10 and WinUI 3, Linux uses Compose Desktop, and HarmonyOS NEXT uses ArkTS. The clients share Kotlin Multiplatform models and remote logic where their toolchains support them.

> This app is not affiliated with MSLTeam in any way. Please read the [Disclaimer](#disclaimer) before use.
> Application ID: `com.wludy.rolithax.launcher`. The package name and signing key changed, so older builds must be installed fresh; migrate old data with the in-app encrypted export/import.

This app integrates the MSLAPI download service: **本服务由MSL开服器提供** ("This service is provided by MSL Server Launcher"). <a href="https://mslmc.cn"><img src="./app/src/main/res/drawable-nodpi/msl_logo.png" alt="MSL logo" width="32"></a> [mslmc.cn](https://mslmc.cn)

## Download

Choose your platform in [GitHub Releases](https://github.com/WLudy1012/RolithaxLauncher/releases). Android APKs are also available from the [CNB mirror](https://cnb.cool/WLudy/RolithaxLauncher/-/releases).

| Package | Description |
| --- | --- |
| `RolithaxLauncher.apk` | Android installer. Local hosting downloads a JRE on first use |
| `RolithaxLauncher-Windows-x64-Setup.exe` | Offline Windows x64 installer with bundled runtimes |
| `RolithaxLauncher-Linux.tar.gz` | Linux x64 archive. Extract it and run `RolithaxLauncher/bin/RolithaxLauncher` |

The Android APK is signed with v2 and v3. The app can install its own updates. See [Updates and versioning](#updates-and-versioning).

## Platforms and migration scope

| Platform | Current scope | Validation boundary |
| --- | --- | --- |
| Android | Remote management, local hosting and Resource Center | Existing capabilities remain; some remote calls now use the shared layer |
| [Windows](windows/README.md) | Multiple Daemons, instance control, console, files, settings, plugins, Resource Center and users | x64 with a C ABI to the Kotlin/Native client |
| [Linux](desktop/README.md) | Multiple Daemons, instance control, console, files, settings, Resource Center and users | x64 with Compose Desktop |
| [HarmonyOS NEXT](harmony/README.md) | Saved Daemons, instance search and control, console and files | Native ARM64 project. HAP packaging and device testing are pending |

The Windows workspace takes layout cues from MSLX and uses an independent WinUI 3 implementation. The feature list below primarily describes Android; Resource Center also covers remote instances on Windows and Linux.

Desktop development packages are available from successful [desktop CI runs](https://github.com/WLudy1012/RolithaxLauncher/actions/workflows/desktop.yml).

## Features

**Connect and manage**
- Save multiple Daemons at once. Everything is addressed by **instance**, and local instances are merged with each Daemon's instances in a single list.
- Android and Windows offer MSLX Daemon, MCSL Future, MCSManager 10 and Pterodactyl in the connection picker. View instances and logs, send console commands and control server power. [Setup and supported operations](develop/agent/remote-panels.md)
- Connect to MSLX with an address and API key, or paste the pairing text generated in the Rolithax Center. Android can also scan the QR code. [Rolithax Daemon plugin](https://github.com/WLudy1012/Rolithax-MSLX-plugin)
- Start, stop, restart, force-kill and back up; the EULA prompt guides you when it is not accepted yet. Instances can be pinned, and deletion needs a second confirmation.

**Console**
- Live logs over SignalR with incremental ANSI color and style parsing; send commands, auto-scroll, jump to latest.
- Remote and local instances share the same console UI.
- **Rolithax Schema** turns live logs into native task panels on Android and Windows. The C++ runtime supports XML layouts, YAML rules and restricted Lua. Panels can include images and videos. Use the plugin center to add Git sources, install complete plugins or import a ZIP. [Official source](https://github.com/WLudy1012/rolithax-schema-plugins) [Plugin SDK and CLI](https://github.com/WLudy1012/rolithax-console-sdk) [Template](https://github.com/WLudy1012/rolithax-console-plugin-template)
- When enabling a plugin on an instance, you can check required component versions and grant commands or file operations individually. The MSLX extension gives Schema access to MCDR instance files and administrator-registered host tasks. [Format, grants and compatibility](develop/agent/rolithax-schema.md)

**Create and Resource Center**
- The creation wizard covers basics, server core, Java environment, resources and confirmation, with an online core catalog, remote download, local upload and modpacks.
- Resource Center integrates Modrinth (mods, plugins, modpacks, data packs) and CurseForge (mods) on Android (local and remote), Windows and Linux remote instances (remote CurseForge requires Rolithax Daemon plugin v1.4.0+), with **All Sources** searching both in parallel and deduplicating by slug. A separate **MCIM China mirror** source searches only domestic MCIM endpoints (Modrinth v2 for mods/plugins/modpacks/data packs; CurseForge v1 for mods only), maps results back to Modrinth/CurseForge and reuses the same details, resolution and installation pipeline. Modrinth uses its official API first and falls back to the MCIM mirror; CurseForge uses the MSLAPI public token through the MCIM mirror with official fallback. Downloads prefer MCIM/MSLMC mirrors and then the original CDN, validating host, hash and length for every candidate.
- Click a resource to open its detail page; versions are not chosen manually. Android, Windows and Linux share the same resolution rules: before unified installation, compatible versions are resolved automatically, required dependencies are added, incompatibilities and file conflicts are detected with backtracking, and unresolved conflicts stop installation with an explanation. [Resource Center notes](develop/agent/resource-center.md)

**Local hosting**
- Run a Minecraft Java server on the phone without a Daemon, Termux or proot. See [Local hosting](#local-hosting).

**Settings and security**
- File manager, plugin and mod management, `server.properties` editor, encrypted backup and migration.
- Frosted-glass UI, dynamic color and custom backgrounds; dark theme; a navigation rail on landscape and tablets.
- Runtime logs can be viewed, copied and exported with automatic redaction; after a crash you can file an Issue in one tap.

## Quick start

**Connect to a remote Daemon**

1. Start MSLX Daemon on your computer and have its address and API Key ready.
2. On Android, open **Connections**, tap the plus button and choose **MSLX Daemon**. Enter the address and API key under **Manual connection**, or open **Plugin pairing** to scan the QR code or paste the pairing text.
3. Open the instance list, tap an instance to view logs, send commands, start or stop it.

**Host a server on your phone**

1. Open Overview or Instances, choose New instance, and select Local.
2. Pick a server core and version and finish the wizard; a Java runtime is installed on first use if needed.
3. Start the instance and use the console as usual.

## Local hosting

Instance folders can live in two places; folder names are unique across both:

- **Public storage** (default): `/storage/emulated/0/MSLX/servers/<name>`. You can drop cores, mods and backups in with a file manager. It needs the "All files access" permission on Android 11+; without it the instance is created in private storage instead and you are told so, rather than blocking the server.
- **App-private storage**: `files/mslx/servers/<name>`. No permission needed, but files are only reachable through the in-app file manager.

Two engines:

| Engine | How it works | Limits |
| --- | --- | --- |
| Baseline (in-process JVM) | NDK `dlopen libjvm.so` and creates a JVM, no permission needed | Only one JVM per process; after stopping, fully exit the app before starting again |
| Enhanced (Shizuku) | Launches a real `java` child process with shell privileges | Needs Shizuku; supports concurrent instances, in-place restart and other Java versions, and falls back to the baseline when not authorized |

You can install several Java runtimes in Settings and choose one per instance. A version guard runs before start and blocks a runtime that is too old for the core, with a suggestion:

| Game version | Suggested runtime |
| --- | --- |
| 1.16 and below | Java 8 |
| 1.17 – 1.20.4 | Java 17 |
| 1.20.5+ | Java 21 |
| 26.x+ | Java 25 |

Android runtimes are stored in [`runtimes/android`](runtimes/android). The app downloads from the CNB mirror first, falls back to GitHub, and verifies SHA-256 before installation. A foreground service keeps the server running, and you can stop it from the notification.

## Security

- HTTPS by default: addresses without a scheme get `https://`, and plain `http://` is upgraded. Cleartext is kept only if you explicitly allow it on the connect page and accept the warning, for trusted LANs only.
- Self-signed certificates are trusted only for the Daemons you configure; MSLAPI, GitHub and other public services use the system trust chain.
- API Keys are encrypted with Android Keystore AES-GCM and excluded from system backups; in-app export/import uses a separate passphrase-encrypted archive and never exports the Keystore key.
- Downloads are streamed and digest-verified; extraction limits paths, per-file size, total size and entry count; running instances cannot be deleted or moved.
- Logs only contain redacted information, with no addresses, paths, tokens or API Keys.

## Updates and versioning

- **Stable**: tag without suffix (for example `v1.8.0`). **Beta**: tag with `-Beta`. **Forced update**: tag with `-Force`; the client cannot skip it.
- The "Update channel" setting defaults to Stable; the Beta channel receives both stable and Beta releases. Updates are downloaded, verified in the app, then handed to the system installer.
- Updates are fetched from the CNB mirror first and fall back to GitHub Releases.
- Versions are compared numerically segment by segment, so a stable release must have a higher version than the Beta with the same number, or Beta users will not receive it.

## Build

Requirements: JDK 17+, Android SDK Platform 35, NDK 28.2.13676358.

```bash
./gradlew :app:compileDebugKotlin     # compile check
./gradlew :app:testDebugUnitTest      # unit tests
./gradlew assembleDebug               # debug APK
./gradlew assembleRelease             # signed release, needs keystore.properties
```

The first sync needs network access. In mainland China, set `MSLX_MAVEN_GOOGLE_MIRROR` and `MSLX_MAVEN_CENTRAL_MIRROR` to use mirror repositories.
On Windows, `pack-release.ps1` builds and verifies `build/dist/RolithaxLauncher.apk`. See the [signing configuration](develop/agent/delivery.md#签名配置). Rebuild the `LD_PRELOAD` shim with `build-shim.ps1`.

Use JDK 21 for Linux desktop packaging. Linux UI tests require a display session or Xvfb. The native Windows build uses .NET 10 and Kotlin/Native. See the [Windows build instructions](windows/README.md).

```bash
./gradlew :shared:desktopTest :desktop:test
./gradlew :desktop:createDistributable
```

Windows/Linux workflows upload platform-specific application archives with a bundled runtime. See the [HarmonyOS build notes](harmony/README.md) for its separate toolchain and validation limits.

## Project layout

The multiplatform modules are `app` for Android, `shared` for the KMP remote core, `windows` for WinUI 3, `desktop` for Linux, and `harmony` for HarmonyOS NEXT.

```text
app/src/main/java/com/wludy/rolithax/launcher/
├── RolithaxApplication.kt   Application and dependency container
├── MainActivity.kt          Single activity, disclaimer gate, update and crash entry
├── localengine/             NativeVm and JNI declarations
├── data/
│   ├── remote/              Retrofit, SignalR, network clients
│   ├── localengine/         Local instances, JRE, engines, keep-alive
│   ├── resources/           Resource providers, Room, Paging, installation
│   └── ...                  Repositories, settings, crypto, backup, logging
└── ui/                      home / instances / console / create / servers / settings / ...
app/src/main/cpp/            Native bridge for the in-process JVM
```

Architecture, API contracts, security constraints and the release process are documented in [`develop/agent/`](develop/agent/README.md) (in Chinese).

## Related repositories

- The Daemon extension provides pairing, instance icons and remote resource installation, plus Schema APIs for MCDR directory discovery, version checks and host tasks. [Rolithax-MSLX-plugin](https://github.com/WLudy1012/Rolithax-MSLX-plugin)
- [RolithaxLauncher-website](https://github.com/WLudy1012/RolithaxLauncher-website): project website and download page.

## Feedback

Open an issue on [Issues](https://github.com/WLudy1012/RolithaxLauncher/issues) with your version and redacted logs (Settings → Runtime logs). After a crash the app offers to file one for you.

## License

Licensed under the [GNU AGPL-3.0](LICENSE), consistent with upstream [MSLX](https://github.com/MSLTeam/MSLX). Copyright (C) 2026 WLudy1012.
Third-party components and the bundled runtime are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md), also available offline in the app under Settings → About → Legal.

## Disclaimer

This is an **independent third-party app** and has no responsibility, affiliation, agency or subordination relationship with MSLTeam. Managing server instances may modify data, read and write files and start or stop processes; public-storage and Shizuku (shell-level) access are high privileges, and you bear all consequences. See [DISCLAIMER.txt](DISCLAIMER.txt) (in Chinese); it must be read and accepted on first launch.
