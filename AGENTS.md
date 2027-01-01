先阅读 [README](README.md) 中的目录与边界。保持 Android 组件名称、网页桥接约定和代理进程接口兼容。原生代理仅从本工程的 `native/` 构建。

在工程根目录运行 `pnpm build:android` 和 `pnpm test:android`。修改打包、资源或 WebView 配置后另运行 `./gradlew :app:lintDebug` 和 `python3 tools/verify-debug-isolation.py`。
