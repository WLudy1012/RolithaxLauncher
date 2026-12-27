# 本机开服与运行时

## 存储布局

本机数据以 `filesDir/rolithax/` 为私有根目录，公共实例可放在设备的 `Rolithax/servers/` 目录。实例目录名在两个存储根之间保持全局唯一，路由和通知只传递安全的目录名，不用显示名称反推路径。

```text
filesDir/rolithax/
├── runtime/<运行时 ID>/     Java 运行时
├── servers/<实例目录>/      server.jar、配置、元数据、世界与日志
└── cache/                   下载和暂存文件

公共存储/Rolithax/servers/<实例目录>/
```

私有目录不需要额外授权，公共目录需要 Android 11 及以上的“所有文件访问”授权。没有权限时创建流程应回退或明确提示，不能假装公共目录写入成功。旧布局迁移必须保留用户数据，失败只影响迁移项，不阻断应用启动。

品牌迁移前的 `filesDir/mslx` 和公共目录 `MSLX` 由 `LocalStorage` 在启动时并入新目录（同名目标保留，不覆盖）；公共目录需要“所有文件访问”授权，授权后首次访问时迁移。Shizuku 暂存区改用 `/data/local/tmp/rolithax`，旧的 `/data/local/tmp/mslx` 不再使用，可在 adb shell 里手动删除。

## 实例文件

`ServerFiles.complete` 负责幂等补全实例文件，并且绝不覆盖用户已经修改的内容：

- `server.jar`：核心下载后的固定文件名。
- `eula.txt` 记录实例的 EULA 选择。新建实例默认写入 `eula=false`。用户可以在向导里主动同意，也可以在首次启动时确认。补全文件、保存设置和重启均保留已有选择。
- `server.properties`：服务端常见配置的默认值。
- `instance.json`：名称、目录、核心、版本、运行时、内存、JVM 参数、保活和创建/更新时间等元数据。
- `ops.json`、白名单、封禁名单等空数据文件。
- `logs/`、`plugins/`、`mods/`、世界目录等运行期目录，按核心类型预建。

实例目录名必须经过消毒、长度限制和路径边界校验。删除、导入、恢复和重命名都不能越过允许的实例根目录；运行中的实例禁止删除或迁移。

### 并发与配置保存

`LocalInstanceAccess` 按目录名协调创建、启动、删除、安装和配置写入。不同实例可独立处理。备份和恢复独占本机实例操作，启动中和运行中的服务端必须先停止。操作失败或取消后释放占用。目录查找排除隐藏暂存目录和越界链接，列表里的磁盘用量最多缓存 15 秒。

`LocalConfigFiles` 只允许编辑受支持的文件，单文件上限 2 MiB。加载失败不能用空文本保存。保存前复查内容，外部修改后先重新加载。

## 引擎选择

本机开服通过 `LocalServerManager` 收敛实例解析、文件补全、运行时校验和引擎选择：

1. 加载实例元数据并解析存储位置。
2. 检查核心文件、运行时和游戏版本匹配关系。
3. 读取全局本机开服设置，合并实例级覆盖配置。
4. 若启用增强模式且 Shizuku 已授权，使用 `ShizukuShellEngine` 启动真实 Java 子进程。
5. 否则使用 `InProcessJvmEngine`，通过 Native 桥接在应用进程内创建 JVM。

### 进程内 JVM

Native 层使用 `dlopen` 加载 `libjvm.so`，查找 `JNI_CreateJavaVM`，再由 Kotlin 调用服务端主类。标准输入、输出和错误输出通过受控管道连接控制台。JVM 创建失败时必须关闭管道、停止日志泵并恢复或避免修改进程级 fd；首次调用前必须完成所有可失败的路径和核心校验。

进程内模式在同一个 Android 进程中只能创建一个 JVM。停止后不能保证原地重启，界面需要提示用户完全退出 App 后再启动，或改用 Shizuku 增强模式。

### Shizuku 增强模式

增强模式用于真实 Java 子进程、多实例并发、原地重启和跨 Java 版本。没有 Shizuku 或权限不足时只给出授权指引，并自动回退到基线引擎；不能偷偷执行未授权的系统写操作。

## Java 运行时

运行时由 `LocalJreManager` 注册表管理。按核心版本建议运行时并在启动前检查兼容性。运行时过旧时阻止启动并提示替换，运行时较新时提示兼容风险。

Android 应用按需从 RolithaxLauncher 的 CNB 镜像或 GitHub 仓库下载 `runtimes/android` 中的归档。安装前校验 SHA-256 和归档结构。

## 保活和网络

CPU 唤醒锁每次申请 30 分钟，按 20 分钟周期在服务运行期间续期。停止与启动失败时取消续期并释放锁。[Android 唤醒锁建议](https://developer.android.com/develop/background-work/background-tasks/awake/wakelock/best-practices)

本机服务端使用前台服务和常驻通知保活，通知提供停止入口。可选的屏幕常亮、唤醒锁、局域网/热点和防火墙诊断只负责提示或经过明确授权的操作；没有 root、Shizuku 或系统权限时不得宣称已经修改系统防火墙。

本机控制台和远程控制台通过同一 `ConsoleController` 契约提供状态、日志、命令、启动、停止、重启和 EULA 事件，界面不应根据引擎类型复制一套交互。
