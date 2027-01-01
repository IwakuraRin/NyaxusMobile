package com.conecode.cloud.transport

import android.content.Context
import android.os.Build
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.conecode.cloud.BuildConfig
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.URL

internal object SecureTransport {
    private var authority = ""
    private var child: Process? = null
    private var port = 0

    @Synchronized
    private fun endpoint(context: Context, uri: URI): Int {
        require(uri.scheme == "https" && uri.host != null && uri.userInfo == null)
        val target = uri.host + ":" + if (uri.port < 0) 443 else uri.port
        if (authority == target && child?.isAlive == true) return port
        child?.destroy()
        val binary = File(context.applicationInfo.nativeLibraryDir, "libconeproxy.so")
        val builder = ProcessBuilder(binary.path, "-authority", target)
        builder.redirectError(ProcessBuilder.Redirect.INHERIT)
        val rootDirs = "/apex/com.android.conscrypt/cacerts:/system/etc/security/cacerts"
        builder.environment()["SSL_CERT_DIR"] = rootDirs
        val process = builder.start()
        try {
            val ready = process.inputStream.bufferedReader().readLine()?.toIntOrNull()
            require(ready != null && ready in 1..65535) { "安全传输启动失败" }
            authority = target
            child = process
            port = ready
            return ready
        } catch (e: Exception) {
            process.destroy()
            throw e
        }
    }

    fun load(context: Context, address: String, ready: () -> Unit) {
        require(WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) { "请更新系统 WebView" }
        val executor = androidx.core.content.ContextCompat.getMainExecutor(context)
        if (debugLocal(address)) {
            ProxyController.getInstance().clearProxyOverride(executor, ready)
            return
        }
        val config = ProxyConfig.Builder()
            .addProxyRule("http://127.0.0.1:" + endpoint(context, URI(address)))
            .removeImplicitRules()
            .build()
        ProxyController.getInstance().setProxyOverride(config, executor, ready)
    }

    fun debugLocal(address: String): Boolean {
        val uri = URI(address)
        return BuildConfig.DEBUG && uri.scheme == "http" && uri.host in setOf("localhost","127.0.0.1","10.0.2.2")
    }

    fun open(context: Context, url: URL): HttpURLConnection {
        val proxy = if (debugLocal(url.toString())) Proxy.NO_PROXY else
            Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", endpoint(context, url.toURI())))
        return (url.openConnection(proxy) as HttpURLConnection).apply {
            if (this is javax.net.ssl.HttpsURLConnection) sslSocketFactory = DeviceIdentity.socketFactory(url.toURI())
            instanceFollowRedirects = false
            connectTimeout = 10000
            readTimeout = 30000
        }
    }
}
