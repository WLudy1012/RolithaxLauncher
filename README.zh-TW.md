<div align="center">

<img src="./app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" alt="Rolithax Launcher" width="96">

# Rolithax Launcher

**Android 本機開服，Windows、Linux 和 HarmonyOS NEXT 遠端管理。**

[![License: AGPL v3](https://img.shields.io/badge/License-AGPL%20v3-blue.svg)](LICENSE)
[![Android CI](https://github.com/WLudy1012/RolithaxLauncher/actions/workflows/android.yml/badge.svg)](https://github.com/WLudy1012/RolithaxLauncher/actions/workflows/android.yml)
[![Desktop CI](https://github.com/WLudy1012/RolithaxLauncher/actions/workflows/desktop.yml/badge.svg?branch=dev)](https://github.com/WLudy1012/RolithaxLauncher/actions/workflows/desktop.yml)
[![Release](https://img.shields.io/github/v/release/WLudy1012/RolithaxLauncher?include_prereleases&label=release)](https://github.com/WLudy1012/RolithaxLauncher/releases)
![Android 7.0+](https://img.shields.io/badge/Android-7.0%2B-3DDC84)

[简体中文](README.md) · **繁體中文** · [English](README.en.md)

</div>

Rolithax Launcher 是 [MSLX Daemon](https://github.com/MSLTeam/MSLX) 的獨立第三方用戶端。Android 使用 Material 3 Compose 管理本機和遠端實例。Windows 使用 .NET 10 與 WinUI 3，Linux 使用 Compose Desktop，HarmonyOS NEXT 使用 ArkTS。各平台依工具鏈能力共用 Kotlin Multiplatform 的遠端邏輯和模型。

> 本應用程式與 MSLTeam 沒有任何隸屬或關聯關係，使用前請先閱讀[免責聲明](#免責聲明)。
> 套件名稱 `com.wludy.rolithax.launcher`。更換套件名稱與簽章後，舊版需全新安裝，舊資料可透過應用程式內的加密匯出／匯入遷移。

本應用程式整合 MSLAPI 下載服務：**本服务由MSL开服器提供**（本服務由 MSL 開服器提供）。<a href="https://mslmc.cn"><img src="./app/src/main/res/drawable-nodpi/msl_logo.png" alt="MSL 開服器 Logo" width="32"></a> [mslmc.cn](https://mslmc.cn)

## 下載

請在 [GitHub Releases](https://github.com/WLudy1012/RolithaxLauncher/releases) 選擇平台對應的附件。Android APK 也可從 [CNB 鏡像](https://cnb.cool/WLudy/RolithaxLauncher/-/releases) 下載。

| 安裝包 | 說明 |
| --- | --- |
| `RolithaxLauncher.apk` | Android 安裝包。首次本機開服時依需求下載 JRE |
| `RolithaxLauncher-Windows-x64-Setup.exe` | Windows x64 離線安裝程式，包含配套執行環境 |
| `RolithaxLauncher-Linux.tar.gz` | Linux x64 壓縮檔，解壓縮後執行 `RolithaxLauncher/bin/RolithaxLauncher` |

Android APK 採用 v2 和 v3 簽章。應用程式內可以檢查並安裝更新，見[更新與版本](#更新與版本)。

## 平台與遷移範圍

| 平台 | 目前範圍 | 驗證邊界 |
| --- | --- | --- |
| Android | 遠端管理、本機開服與資源中心 | 保留既有能力，部分遠端呼叫已接入共用層 |
| [Windows](windows/README.md) | 多 Daemon、實例控制、主控台、檔案、設定、插件、資源中心及使用者管理 | x64，透過 C ABI 共用 Kotlin/Native 用戶端 |
| [Linux](desktop/README.md) | 多 Daemon、實例控制、主控台、檔案、設定、資源中心及使用者管理 | x64，Compose Desktop |
| [HarmonyOS NEXT](harmony/README.md) | 儲存多個 Daemon、搜尋和控制實例、主控台及檔案管理 | 原生 ARM64 專案，HAP 與實機驗收待驗證 |

Windows 工作區參考 MSLX 的管理頁面層級，使用 WinUI 3 獨立實作。下方功能主要描述 Android 端，資源中心同時涵蓋 Windows 與 Linux 遠端實例。

桌面開發包可從成功的[桌面持續整合](https://github.com/WLudy1012/RolithaxLauncher/actions/workflows/desktop.yml)執行中下載。

## 功能

**連線與管理**
- 同時儲存多台 Daemon，所有入口都以**實例**定址，本機實例與各 Daemon 的實例合併在同一份清單中。
- Android 與 Windows 的新增連線頁面提供 MSLX Daemon、MCSL Future、MCSManager 10 和 Pterodactyl。選擇面板後，可檢視實例狀態與日誌、傳送指令並控制電源。 [設定與功能範圍](develop/agent/remote-panels.md)
- MSLX 支援手動填寫位址與 API Key，也可貼上 Rolithax 中心產生的配對原文。Android 還可掃描 QR Code 配對。 [Rolithax Daemon 外掛](https://github.com/WLudy1012/Rolithax-MSLX-plugin)
- 啟動、停止、重新啟動、強制結束、備份；尚未同意 EULA 時會自動引導。實例可置頂，刪除需二次確認。

**主控台**
- 透過 SignalR 即時顯示日誌，並以增量方式解析 ANSI 顏色與樣式；可傳送指令、自動捲動、一鍵回到最新。
- 遠端與本機實例共用同一套主控台介面。
- Android 與 Windows 提供 **Rolithax Schema**。C++ 引擎將即時日誌轉成原生任務面板，支援 XML 版面、YAML 規則、受限 Lua，以及圖片和影片。外掛中心可瀏覽自訂 Git 外掛來源、完整安裝外掛及匯入 ZIP。 [官方外掛來源](https://github.com/WLudy1012/rolithax-schema-plugins) [外掛 SDK 與 CLI](https://github.com/WLudy1012/rolithax-console-sdk) [範本](https://github.com/WLudy1012/rolithax-console-plugin-template)
- 在實例上啟用外掛時可檢查所需元件版本，並逐項授權指令或檔案操作。透過 MSLX 擴充功能，可存取 MCDR 實例檔案及請求管理員預設的主機工作。 [格式、授權與相容範圍](develop/agent/rolithax-schema.md)

**建立與資源中心**
- 建立精靈涵蓋基本資訊、伺服器核心、Java 環境、資源配置與確認，支援線上核心庫、遠端下載、本機上傳與整合包。
- 資源中心整合 Modrinth（模組、外掛、整合包、資料包）與 CurseForge（模組），支援 Android（本機/遠端）、Windows 與 Linux 遠端實例（遠端 CurseForge 需 Rolithax Daemon 外掛 v1.4.0+），預設「全部來源」會並行檢索兩者並依 slug 去重；另有獨立來源「MCIM 國內鏡像」，搜尋只走 MCIM 介面（Modrinth v2 鏡像支援模組/外掛/整合包/資料包，CurseForge v1 鏡像僅模組），結果歸源到 Modrinth/CurseForge 並沿用同一詳情、解析與安裝鏈路。Modrinth 官方 API 優先、失敗回退 MCIM 鏡像；CurseForge 透過 MSLAPI 公共權杖經 MCIM 鏡像優先並回退官方。下載統一優先 MCIM/MSLMC 鏡像再回退原始 CDN，每個候選都校驗主機、摘要與長度。
- 點擊資源進入詳情頁，不需要手動選擇版本。Android、Windows 與 Linux 共用同一套自動解析規則：統一安裝前會自動解析相容版本、遞迴補齊必要相依性、偵測不相容與檔案衝突並回溯決策；無法解決時會停止安裝並說明原因。 [資源中心說明](develop/agent/resource-center.md)

**本機開服**
- 不依賴 Daemon、Termux 或 proot，直接在手機上執行 Minecraft Java 伺服器，詳見[本機開服](#本機開服)。

**設定與安全**
- 檔案管理、外掛與模組管理、`server.properties` 編輯、加密備份與遷移。
- 毛玻璃介面、動態取色與自訂背景；深色主題；橫向與平板使用側邊導覽列。
- 執行日誌可檢視、複製、匯出並自動遮蔽敏感資訊；當機後可一鍵提交 Issue。

## 快速開始

**連線遠端 Daemon**

1. 在電腦上啟動 MSLX Daemon，準備好它的位址與 API Key。
2. 在 Android 開啟「連線」，點選右上角的加號並選擇 MSLX Daemon。使用「手動連線」填寫位址和 API Key，或在外掛配對頁掃描 QR Code 或貼上配對原文。
3. 進入實例清單，點任一實例即可檢視日誌、傳送指令、啟動或停止。

**直接在手機上開伺服器**

1. 在「概覽」或「實例」點選「新增實例」，目標選「本機」。
2. 選擇伺服器核心與版本並完成精靈；首次使用時會視需要安裝 Java 執行環境。
3. 啟動實例，在主控台中照常操作。

## 本機開服

實例資料夾有兩種放法，資料夾名稱在兩個位置之間全域唯一：

- **公用目錄**（預設）：`/storage/emulated/0/MSLX/servers/<實例名>`，可用檔案管理員直接放入核心、模組與備份。需要 Android 11+ 的「所有檔案存取」權限；未授權時不會中斷開服，而是自動改建到私有目錄並提示。
- **應用程式私有目錄**：`files/mslx/servers/<實例名>`，無須授權，但只能透過 App 內的檔案管理讀寫。

兩種引擎：

| 引擎 | 原理 | 限制 |
| --- | --- | --- |
| 基準（行程內 JVM） | NDK `dlopen libjvm.so` 並建立 JVM，無須任何授權 | 一個行程只能建立一個 JVM，停止後需完全結束 App 才能再次啟動 |
| 增強（Shizuku） | 以 shell 權限啟動真正的 `java` 子行程 | 需要 Shizuku 授權；支援多實例並行、原地重啟與跨 Java 版本，未授權時自動回退為基準引擎 |

可在設定中安裝多個 Java 執行環境並依實例選用，啟動前會進行版本檢查（執行環境低於核心要求時直接攔下並給出建議）：

| 遊戲版本 | 建議執行環境 |
| --- | --- |
| 1.16 及以下 | Java 8 |
| 1.17 – 1.20.4 | Java 17 |
| 1.20.5+ | Java 21 |
| 26.x+ | Java 25 |

Android 執行環境存放在本儲存庫的 [`runtimes/android`](runtimes/android)。應用程式優先從 CNB 鏡像下載，失敗時改用 GitHub，安裝前驗證 SHA-256。執行期間由前景服務保持運作，可從通知停止伺服器。

## 安全

- 預設強制 HTTPS：未帶通訊協定的位址會自動補上 `https://`，明文 `http://` 預設升級為 HTTPS；只有在連線頁明確允許並確認風險後才保留明文，且僅限可信任的內部網路。
- 自簽憑證僅對你自行設定的 Daemon 生效；MSLAPI、GitHub 等公開服務仍使用系統信任鏈。
- API Key 以 Android Keystore AES-GCM 加密儲存，不隨系統備份；應用程式內匯出／匯入使用獨立的密碼加密封存檔，不會匯出 Keystore 金鑰。
- 下載一律串流處理並校驗摘要，解壓縮會限制路徑、單檔大小、總大小與項目數；執行中的實例禁止刪除或遷移。
- 日誌只記錄遮蔽後的資訊，不含位址、路徑、Token 與 API Key。

## 更新與版本

- **穩定版**：tag 無後綴（如 `v1.8.0`）。**測試版**：tag 帶 `-Beta`。**強制更新**：tag 帶 `-Force`，用戶端無法略過。
- 設定頁的「更新頻道」預設為穩定版；測試頻道會同時接收穩定版與 Beta。更新會在應用程式內下載並校驗後交給系統安裝程式。
- 更新優先從 CNB 鏡像下載，失敗時回退至 GitHub Releases。
- 版本依數字逐段比較，因此正式版的版本號必須高於同號的 Beta，否則 Beta 使用者不會收到它。

## 建置

需求：JDK 17+、Android SDK Platform 35、NDK 28.2.13676358。

```bash
./gradlew :app:compileDebugKotlin     # 編譯檢查
./gradlew :app:testDebugUnitTest      # 單元測試
./gradlew assembleDebug               # Debug APK
./gradlew assembleRelease             # 簽章 Release，需要 keystore.properties
```

首次同步需要連網。中國大陸網路可設定 `MSLX_MAVEN_GOOGLE_MIRROR` 與 `MSLX_MAVEN_CENTRAL_MIRROR` 以使用鏡像倉庫。
Windows 上可執行 `pack-release.ps1` 建置並驗證 `build/dist/RolithaxLauncher.apk`。請參考[簽章設定](develop/agent/delivery.md#签名配置)。`LD_PRELOAD` 墊片以 `build-shim.ps1` 重新編譯。

Linux 桌面打包使用 JDK 21，沒有顯示工作階段時透過 Xvfb 執行 UI 測試。Windows 原生建置需要 .NET 10 與 Kotlin/Native，見 [Windows 建置說明](windows/README.md)。

```bash
./gradlew :shared:desktopTest :desktop:test
./gradlew :desktop:createDistributable
```

Windows/Linux 工作流程會分別上傳包含執行環境的應用程式壓縮包。HarmonyOS 的工具鏈與驗證邊界見[鴻蒙建置說明](harmony/README.md)。

## 專案結構

多平台模組包括 Android 的 `app`、KMP 遠端核心 `shared`、Windows 的 `windows`、Linux 的 `desktop` 和 HarmonyOS NEXT 的 `harmony`。

```text
app/src/main/java/com/wludy/rolithax/launcher/
├── RolithaxApplication.kt   Application 與相依容器
├── MainActivity.kt          單一 Activity、免責閘門、更新與當機入口
├── localengine/             NativeVm 與 JNI 宣告
├── data/
│   ├── remote/              Retrofit、SignalR、網路用戶端
│   ├── localengine/         本機實例、JRE、引擎、保活
│   ├── resources/           資源 Provider、Room、Paging、安裝
│   └── ...                  倉庫、設定、加密、備份、日誌
└── ui/                      home / instances / console / create / servers / settings / ...
app/src/main/cpp/            行程內 JVM 的 Native 橋接
```

架構、介面契約、安全限制與發佈流程見 [`develop/agent/`](develop/agent/README.md)（簡體中文）。

## 相關倉庫

- Daemon 擴充功能提供配對、實例圖示與資源遠端安裝，以及 Schema 所需的 MCDR 目錄辨識、版本檢查與主機工作介面。 [Rolithax-MSLX-plugin](https://github.com/WLudy1012/Rolithax-MSLX-plugin)
- [RolithaxLauncher-website](https://github.com/WLudy1012/RolithaxLauncher-website)：專案官網與下載頁。

## 回報問題

請至 [Issues](https://github.com/WLudy1012/RolithaxLauncher/issues) 提交，並附上版本號與已遮蔽的日誌（設定 → 執行日誌）。當機後應用程式會提示一鍵提交。

## 開源授權

以 [GNU AGPL-3.0](LICENSE) 開源，與上游 [MSLX](https://github.com/MSLTeam/MSLX) 一致。Copyright (C) 2026 WLudy1012。
第三方元件與執行環境的授權見 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)，也可在應用程式內「設定 → 關於 → 合規與授權」離線檢視。

## 免責聲明

本應用程式是**獨立的第三方應用程式**，與 MSLTeam 不存在任何責任、關聯、代理或隸屬關係。管理伺服器實例可能涉及資料修改、檔案讀寫與行程啟停，公用目錄授權與 Shizuku（shell 層級）授權皆屬高權限，由此產生的一切後果由使用者自行承擔。完整聲明見 [DISCLAIMER.txt](DISCLAIMER.txt)（簡體中文），首次啟動時需閱讀並同意。
