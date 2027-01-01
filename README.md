# Nyaxus Mobile

这是独立的 Android Studio 工程。应用沿用 `com.conecode.cloud`，最低支持 Android 8.0（API 26）。Kotlin 负责 WebView、设备权限、本机连接器、后台提醒和远控。Gradle 从本工程的 Go 源码编译手机代理，构建时无需服务端源码或运行中的服务器。

## 构建

用 Android Studio 打开本目录，或在本目录执行下面的命令。需要 JDK 17、Android SDK Platform 35、Build Tools 34.0.0、NDK 28.2.13676358 和 Go 1.27 或更高版本。构建脚本使用 POSIX shell。确保 Gradle 进程能从 `PATH` 找到 `go`。首次构建需要下载 Gradle、Maven 和 Go 依赖。

用 `ANDROID_HOME` 或根目录的 `local.properties` 中的 `sdk.dir` 配置 SDK。默认从 SDK 的 `ndk/` 目录查找对应版本，可用 `ANDROID_NDK_HOME` 指向其他安装位置。

```sh
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest :app:lintDebug
(cd native && go test ./...)
python3 tools/verify-debug-isolation.py
```

也可以用 `pnpm build:android` 构建，或用 `pnpm test:android` 运行 Kotlin 和 Go 测试。`pnpm check` 会依次构建调试包、运行测试并检查 APK。直接使用 Gradle 时无需 Node.js。

| 产物 | 位置 |
| --- | --- |
| 可安装的调试包 | `app/build/outputs/apk/debug/app-debug.apk` |
| 未签名发行包 | `app/build/outputs/apk/release/app-release-unsigned.apk` |

运行 `./gradlew :app:assembleRelease` 生成发行包。发布前需要使用原应用的发行密钥签名。密钥和机器本地设置不随工程分发。

## 连接服务

首次启动时输入服务的 HTTPS 根地址或完整网页地址，如 `https://example.com/mobile`。支持部署路径前缀。网页、登录和 API 由 Nyaxus 服务提供，网页更新无需重打 APK。WebView 需要支持代理覆盖和文档启动脚本。

调试本机服务时，先在电脑启动同时提供 `/mobile`、共享登录资源和 API 的服务。假设其监听端口为 8787，连接测试设备后执行以下命令，在应用中输入 `http://localhost:8787/mobile`。

```sh
adb reverse tcp:8787 tcp:8787
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

只有调试包允许使用 HTTP 访问 `localhost`、`127.0.0.1` 和模拟器宿主机 `10.0.2.2`。远程入口需要支持配套的 HTTP/3 网关和设备证书。浏览器页面通过应用注入的 `window.AndroidBridge` 调用原生能力。

## 目录与边界

Kotlin 源文件位于 [app/src/main/kotlin/com/conecode/cloud](app/src/main/kotlin/com/conecode/cloud/)。三个系统组件保留原有的类名与清单声明。

| 目录或文件 | 职责 |
| --- | --- |
| `MainActivity.kt` | WebView 生命周期、页面导航、文件选择、下载和网页桥接 |
| `PrivateDesktopActivity.kt`、`TakeoverJob.kt` | 远控入口和系统后台任务 |
| `features/connection`、`features/permissions`、`features/records` | 连接状态、媒体和设备权限、用户选择的本机数据 |
| `features/desktop` | 远控配对、画面、剪贴板和音频 |
| `transport` | 服务器地址、设备身份、代理进程、受限长度的响应读取 |
| [native](native/) | `cmd/phoneproxy` 为代理入口，`internal` 内仅保留客户端使用的传输策略和中继连接逻辑 |
| [app/src/test](app/src/test/) | 本地 JVM 单元测试 |
| [tools](tools/) | 用 SDK 工具核验四种 ABI、备份规则和 WebView 访问设置 |

系统组件调用功能包和传输层。功能包之间保持独立，传输层不依赖界面。代理通过进程参数接收目标地址并在标准输出返回本机端口。Gradle 将四种架构的 `libconeproxy.so` 写入 `app/build/cone-jni`，不需要手动复制二进制文件。

设备权限与回调见[权限说明](docs/permissions.md)。

## 许可证

Nyaxus Mobile 采用 [MIT 许可证](LICENSE)。第三方组件沿用各自的许可证。
