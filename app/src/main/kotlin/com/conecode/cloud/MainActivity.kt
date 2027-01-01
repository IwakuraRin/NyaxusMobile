package com.conecode.cloud

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.conecode.cloud.features.connection.ConnectionScreen
import com.conecode.cloud.features.permissions.DevicePermissions
import com.conecode.cloud.features.permissions.allowedMediaResources
import com.conecode.cloud.features.permissions.sameMediaOrigin
import com.conecode.cloud.features.records.LocalRecords
import com.conecode.cloud.transport.DeviceIdentity
import com.conecode.cloud.transport.SecureTransport
import com.conecode.cloud.transport.mobileServerBase
import java.io.File
import java.net.URI
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private data class PendingDownload(
        val url: String,
        val userAgent: String,
        val contentDisposition: String,
        val mimeType: String
    )

    private lateinit var connectionStatus: ConnectionScreen
    private var failedPage: String? = null
    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingCameraPhotoUri: Uri? = null
    private var pendingFileChooserParams: WebChromeClient.FileChooserParams? = null
    private var pendingWebPermissionRequest: PermissionRequest? = null
    private var activeBridgePermKey: String? = null
    private val sequentialPermQueue = ArrayDeque<String>()
    private var lastBackAt = 0L

    private val devicePermissions by lazy { DevicePermissions(this, prefs) }
    private val prefs by lazy { getSharedPreferences("conecode_prefs", Context.MODE_PRIVATE) }

    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val cb = filePathCallback
            filePathCallback = null
            val captureUri = pendingCameraPhotoUri
            pendingCameraPhotoUri = null
            if (cb == null) return@registerForActivityResult

            val uris = when {
                result.resultCode != RESULT_OK -> null
                captureUri != null -> arrayOf(captureUri)
                else -> {
                    val data = result.data
                    val clip = data?.clipData
                    val selected = if (clip != null) (0 until clip.itemCount).map { clip.getItemAt(it).uri }
                        else listOfNotNull(data?.data)
                    if (selected.isEmpty() || !selected.all { uri ->
                        uri != null && uri.scheme == "content" && android.provider.DocumentsContract.isDocumentUri(this@MainActivity, uri) &&
                            uri.authority?.substringAfterLast('@') != "${packageName}.fileprovider" &&
                            checkUriPermission(uri, android.os.Process.myPid(), android.os.Process.myUid(),
                                Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED
                    }) null else selected.filterNotNull().toTypedArray()
                }
            }
            cb.onReceiveValue(uris)
        }

    // Dedicated launcher for Bridge-driven single & sequential permission requests
    private val bridgePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            val finishedKey = activeBridgePermKey
            activeBridgePermKey = null
            if (finishedKey == "notifications") refreshTakeoverNotices()
            notifyWebPermissionsUpdated(finishedKey)
            if (sequentialPermQueue.isNotEmpty()) {
                processNextSequentialPermission()
            }
        }

    // Dedicated launcher for WebChromeClient.onPermissionRequest (audio / video)
    private val webPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            val req = pendingWebPermissionRequest
            pendingWebPermissionRequest = null
            if (req != null) {
                finishMediaRequest(req)
            }
            notifyWebPermissionsUpdated(null)
        }

    // Dedicated launcher for camera capture triggered from <input capture="environment">
    private val cameraChooserPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val params = pendingFileChooserParams
            pendingFileChooserParams = null
            if (granted) {
                launchCameraCaptureOrFallback(params)
            } else {
                Toast.makeText(this, "未授予相机权限，无法直接拍照上传", Toast.LENGTH_SHORT).show()
                filePathCallback?.onReceiveValue(null)
                filePathCallback = null
            }
            notifyWebPermissionsUpdated("camera")
        }

    private fun trustedMediaOrigin(request: PermissionRequest) =
        sameMediaOrigin(getServerUrl(), request.origin.toString())

    private fun finishMediaRequest(request: PermissionRequest) {
        val allowed = allowedMediaResources(request.resources,
            devicePermissions.isPermissionGranted(Manifest.permission.CAMERA), devicePermissions.isPermissionGranted(Manifest.permission.RECORD_AUDIO))
        if (trustedMediaOrigin(request) && allowed.isNotEmpty()) request.grant(allowed) else request.deny()
    }

    // Only explicit taps on the mobile connector links can launch installed apps.
    // OAuth links and redirects must continue to the browser with their full URL.
    private val connectorApps = mapOf(
        "https://mail.google.com/" to "com.google.android.gm",
        "https://calendar.google.com/" to "com.google.android.calendar",
        "https://outlook.live.com/mail/" to "com.microsoft.office.outlook",
        "https://www.facebook.com/login/" to "com.facebook.katana",
        "https://github.com/notifications" to "com.github.android",
        "https://slack.com/signin" to "com.Slack",
        "https://www.notion.so/login" to "notion.id",
        "https://linear.app/login" to "app.linear",
        "https://www.figma.com/login" to "com.figma.mirror",
        "https://www.dropbox.com/home" to "com.dropbox.android",
        "https://discord.com/channels/@me" to "com.discord",
        "https://id.atlassian.com/login" to "com.atlassian.android.jira.core",
        "https://open.spotify.com/" to "com.spotify.music",
        "https://x.com/home" to "com.twitter.android"
    )

    private fun tryLaunch(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (_: android.content.ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private var bridgeScript: ScriptHandler? = null
    @Volatile private var bridgeKey = ""
    private val bridge = AndroidBridge()

    private inner class BridgeEndpoint {
        @JavascriptInterface
        fun invoke(key: String, payload: String): String {
            if (key.isEmpty() || key != bridgeKey) return ""
            val args = runCatching { JSONArray(payload) }.getOrNull() ?: return ""
            return when (args.optString(0)) {
                "localGranted" -> bridge.localGranted(args.optString(1)).toString()
                "getPermissionsStatus" -> bridge.getPermissionsStatus()
                "getSystemTheme" -> if (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES) "dark" else "light"
                else -> {
                    when (args.optString(0)) {
                        "openPrivateDesktop" -> bridge.openPrivateDesktop()
                        "syncTakeoverNotices" -> bridge.syncTakeoverNotices()
                        "openLocalApp" -> bridge.openLocalApp(args.optString(1))
                        "newCalendarEvent" -> bridge.newCalendarEvent()
                        "pickLocal" -> bridge.pickLocal(args.optString(1), args.optString(2))
                        "connectLocal" -> bridge.pickLocal(args.optString(1), args.optString(2), true)
                        "setLandscape" -> bridge.setLandscape(args.optBoolean(1))
                        "setTheme" -> bridge.setTheme(args.optString(1))
                        "requestPermission" -> bridge.requestPermission(args.optString(1))
                        "requestAllPermissions" -> bridge.requestAllPermissions()
                        "openAppSettings" -> bridge.openAppSettings()
                    }
                    ""
                }
            }
        }
    }

    private fun installMobileBridge() {
        require(WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) { "请更新系统 WebView" }
        val page = URI(mobileUrl())
        val key = java.util.UUID.randomUUID().toString()
        bridgeKey = key
        bridgeScript?.remove()
        // A sandboxed frame must never receive the capability, even if its URL has the same host.
        val script = """
            (() => {
                if (window !== window.top || location.pathname !== ${JSONObject.quote(page.rawPath)}) return;
                const api = {supportsCompose:true};
                for (const method of ['openPrivateDesktop','syncTakeoverNotices','newCalendarEvent',
                    'localGranted','connectLocal','pickLocal','openLocalApp','setLandscape','setTheme','getSystemTheme','getPermissionsStatus',
                    'requestPermission','requestAllPermissions','openAppSettings']) {
                    api[method] = (...args) => {
                        const result = window.ConeNative.invoke('${key}', JSON.stringify([method, ...args]));
                        return method === 'localGranted' ? result === 'true' : result;
                    };
                }
                window.AndroidBridge = Object.freeze(api);
            })();
        """.trimIndent()
        bridgeScript = WebViewCompat.addDocumentStartJavaScript(webView, script, setOf("${page.scheme}://${page.rawAuthority}"))
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, true)
        webView = WebView(this)
        connectionStatus = ConnectionScreen(this) { connectTo(failedPage ?: mobileUrl()) }
        connectionStatus.render(error = false)
        setContentView(FrameLayout(this).apply {
            addView(webView)
            addView(connectionStatus)
        })

        configureWebView()
        setupBackNavigation()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Leave the rest of both edges available for Android's Back gesture.
            webView.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                val density = view.resources.displayMetrics.density
                val center = view.height / 2
                val half = minOf(center, (96 * density).toInt())
                view.systemGestureExclusionRects = if (view.width <= 430 * density && half > 0) {
                    listOf(Rect(0, center - half, (32 * density).toInt(), center + half))
                } else emptyList()
            }
        }
        if (!openTakeover(intent)) loadMobileApp()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openTakeover(intent)
    }

    private fun openTakeover(intent: Intent): Boolean {
        if (intent.action != "com.conecode.cloud.TAKEOVER") return false
        val uri = intent.data ?: return false
        if (uri.toString().substringBefore('?') != mobileUrl()) return false
        val guid = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        val id = uri.getQueryParameter("task") ?: return false
        val session = uri.getQueryParameter("session") ?: return false
        if (!guid.matches(session)) return false
        if (uri.getQueryParameter("goals") == "1" && (id == "daily" || guid.matches(id))) {
            connectTo(mobileUrl() + "?goals=1&session=" + session)
            return true
        }
        if (!guid.matches(id)) return false
        connectTo(mobileUrl() + "?task=" + id + "&session=" + session)
        return true
    }

    private fun refreshTakeoverNotices() {
        TakeoverJob.enable(applicationContext)
        TakeoverJob.check(applicationContext)
    }

    override fun onResume() {
        super.onResume()
        if (::webView.isInitialized) {
            notifyWebPermissionsUpdated(null)
            if (mobilePage()) webView.evaluateJavascript("window.__localRefresh?.()",null)
            refreshTakeoverNotices()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        // Attachments come through the system picker, never through WebView URL loading.
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        @Suppress("DEPRECATION")
        settings.allowFileAccessFromFileURLs = false
        @Suppress("DEPRECATION")
        settings.allowUniversalAccessFromFileURLs = false
        settings.mediaPlaybackRequiresUserGesture = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = false
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.setSupportZoom(true)
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        settings.userAgentString = "${settings.userAgentString} NyaxusAndroid/1.0"

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }


        webView.addJavascriptInterface(BridgeEndpoint(), "ConeNative")
        webView.webViewClient = object : WebViewClient() {
            override fun onReceivedClientCertRequest(view: WebView, request: android.webkit.ClientCertRequest) {
                val origin = URI(getServerUrl())
                if (!DeviceIdentity.matches(origin, request.host, request.port)) {
                    request.cancel()
                    return
                }
                val entry = runCatching { DeviceIdentity.forOrigin(origin) }.getOrNull()
                if (entry == null) request.cancel() else request.proceed(entry.privateKey, DeviceIdentity.certificates(entry))
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (failedPage == url) return
                failedPage = null
                connectionStatus.visibility = View.VISIBLE
                connectionStatus.render(error = false)
                webView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (failedPage == null && view.url == url) {
                    connectionStatus.visibility = View.GONE
                    webView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                }
            }

            private fun connectionFailed(url: String) {
                if (failedPage == url) return
                failedPage = url
                connectionStatus.visibility = View.VISIBLE
                connectionStatus.render(error = true)
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url ?: return false
                val origin = Uri.parse(getServerUrl())
                fun effectivePort(uri: Uri) = if (uri.port >= 0) uri.port else if (uri.scheme == "https") 443 else 80
                if (url.scheme == origin.scheme && url.host.equals(origin.host, ignoreCase = true) &&
                    effectivePort(url) == effectivePort(origin)) return false
                if (request.isForMainFrame && url.scheme in setOf("https", "http") && !url.host.isNullOrBlank()) {
                    val app = connectorApps[url.toString()]
                    if (app != null && request.hasGesture() && !request.isRedirect && mobilePage()) {
                        val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                            .setPackage(app).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        if (tryLaunch(launch)) return true
                    }
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, url).addCategory(Intent.CATEGORY_BROWSABLE))
                    } catch (_: android.content.ActivityNotFoundException) {
                        Toast.makeText(this@MainActivity, "未找到可打开此链接的浏览器", Toast.LENGTH_SHORT).show()
                    } catch (_: SecurityException) {
                        Toast.makeText(this@MainActivity, "系统拒绝打开此链接", Toast.LENGTH_SHORT).show()
                    }
                }
                return true
            }

            override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, response: WebResourceResponse?) {
                if (request?.isForMainFrame == true && response != null && response.statusCode >= 400) {
                    connectionFailed(request.url.toString())
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    connectionFailed(request.url.toString())
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                params: FileChooserParams?
            ): Boolean {
                if (filePathCallback != null) {
                    callback?.onReceiveValue(null)
                    return true
                }
                filePathCallback = callback
                pendingCameraPhotoUri = null

                val wantsCamera = params?.isCaptureEnabled == true
                if (wantsCamera) {
                    if (devicePermissions.isPermissionGranted(Manifest.permission.CAMERA)) {
                        return launchCameraCaptureOrFallback(params)
                    }
                    devicePermissions.markPermissionAsked("camera")
                    pendingFileChooserParams = params
                    cameraChooserPermissionLauncher.launch(Manifest.permission.CAMERA)
                    return true
                }

                return launchStandardFileChooser(params)
            }

            override fun onPermissionRequestCanceled(request: PermissionRequest?) {
                if (pendingWebPermissionRequest === request) pendingWebPermissionRequest = null
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                request ?: return
                if (!trustedMediaOrigin(request) || pendingWebPermissionRequest != null) {
                    request.deny()
                    return
                }
                val missing = mutableListOf<String>()
                if (request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE) &&
                    !devicePermissions.isPermissionGranted(Manifest.permission.RECORD_AUDIO)
                ) {
                    devicePermissions.markPermissionAsked("microphone")
                    missing.add(Manifest.permission.RECORD_AUDIO)
                }
                if (request.resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE) &&
                    !devicePermissions.isPermissionGranted(Manifest.permission.CAMERA)
                ) {
                    devicePermissions.markPermissionAsked("camera")
                    missing.add(Manifest.permission.CAMERA)
                }
                if (missing.isEmpty()) {
                    finishMediaRequest(request)
                } else {
                    pendingWebPermissionRequest = request
                    webPermissionLauncher.launch(missing.toTypedArray())
                }
            }
        }

        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            val dl = PendingDownload(url, userAgent, contentDisposition, mimeType)
            enqueueDownload(dl)
        }
    }

    private fun launchCameraCaptureOrFallback(params: WebChromeClient.FileChooserParams?): Boolean {
        return try {
            val dir = File(cacheDir, "captures").apply { mkdirs() }
            val photoFile = File.createTempFile("nyaxus_", ".jpg", dir)
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", photoFile)
            pendingCameraPhotoUri = uri
            val captureIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                putExtra(MediaStore.EXTRA_OUTPUT, uri)
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            fileChooserLauncher.launch(captureIntent)
            true
        } catch (_: Exception) {
            pendingCameraPhotoUri = null
            launchStandardFileChooser(params)
        }
    }

    private fun launchStandardFileChooser(params: WebChromeClient.FileChooserParams?): Boolean {
        val types = params?.acceptTypes.orEmpty().flatMap { it.split(',') }
            .map { it.trim() }.filter { '/' in it }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = types.singleOrNull() ?: "*/*"
            if (types.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params?.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE)
        }
        return try {
            val picker = packageManager.resolveActivity(intent, PackageManager.MATCH_SYSTEM_ONLY)
                ?: throw android.content.ActivityNotFoundException()
            intent.setClassName(picker.activityInfo.packageName, picker.activityInfo.name)
            fileChooserLauncher.launch(intent)
            true
        } catch (_: Exception) {
            filePathCallback = null
            false
        }
    }

    private fun enqueueDownload(dl: PendingDownload) {
        val target = runCatching { URI(dl.url) }.getOrNull() ?: return
        val base = URI(getServerUrl())
        if (base.resolve(target).let { it.scheme != base.scheme || it.rawAuthority != base.rawAuthority }) return
        currentDownload = dl
        saveDocument.launch(URLUtil.guessFileName(dl.url, dl.contentDisposition, dl.mimeType))
    }

    private var currentDownload: PendingDownload? = null
    private val saveDocument = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { destination ->
        val dl = currentDownload
        currentDownload = null
        if (destination != null && dl != null) {
            val cookie = CookieManager.getInstance().getCookie(dl.url)
            Thread {
                val result = runCatching {
                    val conn = SecureTransport.open(this, java.net.URL(dl.url))
                    try {
                        cookie?.let { conn.setRequestProperty("Cookie", it) }
                        require(conn.responseCode == 200)
                        conn.inputStream.use { input ->
                            requireNotNull(contentResolver.openOutputStream(destination)).use { input.copyTo(it) }
                        }
                    } finally { conn.disconnect() }
                }
                runOnUiThread { Toast.makeText(this, if (result.isSuccess) "已保存" else "下载失败", Toast.LENGTH_SHORT).show() }
            }.start()
        }
    }

    // ================= PERMISSIONS MANAGEMENT =================

    private fun notifyWebPermissionsUpdated(changedKey: String?) {
        val snapshot = devicePermissions.buildPermissionsSnapshotJson()
        val keyArg = if (changedKey != null) JSONObject.quote(changedKey) else "null"
        runOnUiThread {
            webView.evaluateJavascript(
                "window.__coneOnPermissionsUpdated && window.__coneOnPermissionsUpdated($snapshot, $keyArg);",
                null
            )
        }
    }

    private fun requestSinglePermissionByKey(key: String, fromQueue: Boolean = false) {
        val state = devicePermissions.getPermissionState(key)
        if (state == "granted" || state == "auto") {
            notifyWebPermissionsUpdated(key)
            if (fromQueue && sequentialPermQueue.isNotEmpty()) processNextSequentialPermission()
            return
        }

        when (key) {
            "battery_optimization" -> {
                try {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                } catch (_: Exception) {
                    try {
                        startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    } catch (_: Exception) {
                        openSystemAppSettings()
                    }
                }
                return
            }
            "notifications" -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    openNotificationSettings()
                    return
                }
            }
        }

        if (state == "permanently_denied") {
            if (fromQueue) {
                if (sequentialPermQueue.isNotEmpty()) processNextSequentialPermission()
                return
            }
            Toast.makeText(this, "该权限已被拒绝，请在系统设置中手动开启", Toast.LENGTH_SHORT).show()
            openSystemAppSettings()
            return
        }

        val perms = devicePermissions.runtimePermissionsForKey(key)
        if (perms.isEmpty()) {
            notifyWebPermissionsUpdated(key)
            if (fromQueue && sequentialPermQueue.isNotEmpty()) processNextSequentialPermission()
            return
        }

        devicePermissions.markPermissionAsked(key)
        activeBridgePermKey = key
        bridgePermissionLauncher.launch(perms)
    }

    private fun startSequentialPermissionRequest() {
        sequentialPermQueue.clear()
        val orderedRuntimeKeys = listOf("camera", "photos", "microphone", "notifications", "storage")
        for (k in orderedRuntimeKeys) {
            val st = devicePermissions.getPermissionState(k)
            if (st == "denied" || st == "limited") {
                sequentialPermQueue.addLast(k)
            }
        }
        if (sequentialPermQueue.isEmpty()) {
            Toast.makeText(this, "所有可弹窗申请的权限均已就绪", Toast.LENGTH_SHORT).show()
            notifyWebPermissionsUpdated(null)
            return
        }
        processNextSequentialPermission()
    }

    private fun processNextSequentialPermission() {
        val nextKey = sequentialPermQueue.removeFirstOrNull() ?: return
        requestSinglePermissionByKey(nextKey, fromQueue = true)
    }

    private fun openSystemAppSettings() {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", packageName, null)
            }
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "无法打开系统应用设置", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openNotificationSettings() {
        try {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            }
            startActivity(intent)
        } catch (_: Exception) {
            openSystemAppSettings()
        }
    }

    // ================= NAVIGATION & SERVER CONFIG =================

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript("window.__coneHandleBack ? window.__coneHandleBack() : false") { res ->
                    if (res == "true") return@evaluateJavascript
                    if (webView.canGoBack()) {
                        webView.goBack()
                    } else {
                        val now = System.currentTimeMillis()
                        if (now - lastBackAt < 1800L) {
                            finish()
                        } else {
                            lastBackAt = now
                            Toast.makeText(this@MainActivity, "再按一次退出 Nyaxus", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        })
    }

    private fun getServerUrl(): String {
        return mobileServerBase(prefs.getString("server_url", null)) ?: if (prefs.contains("server_url")) "" else BuildConfig.DEFAULT_SERVER_URL
    }

    private fun mobileUrl() = "${getServerUrl()}/mobile"

    private fun loadMobileApp() {
        connectTo(mobileUrl())
    }

    private var navigationGeneration = 0
    private fun connectTo(url: String) {
        failedPage = null
        connectionStatus.visibility = View.VISIBLE
        connectionStatus.render(error = false)
        val generation = ++navigationGeneration
        if (mobileServerBase(getServerUrl()) == null) {
            val input = EditText(this).apply { hint = "https://example.com" }
            AlertDialog.Builder(this).setTitle("HTTPS 服务器地址").setView(input)
                .setPositiveButton("连接") { _, _ ->
                    val base = mobileServerBase(input.text.toString())
                    if (base == null) {
                        connectionStatus.render(error = true)
                    } else {
                        CookieManager.getInstance().removeAllCookies {
                            prefs.edit().putString("server_url", base).apply()
                            loadMobileApp()
                        }
                    }
                }.setOnCancelListener { connectionStatus.render(error = true) }.show()
            return
        }
        try {
            installMobileBridge()
            SecureTransport.load(this, url) {
                if (generation == navigationGeneration && !isDestroyed) webView.loadUrl(url)
            }
        } catch (e: Exception) {
            failedPage = url
            connectionStatus.render(error = true)
            Toast.makeText(this, e.message ?: "安全连接不可用", Toast.LENGTH_LONG).show()
        }
    }

    private val sources = mapOf(
        "contacts" to ("通讯录" to Manifest.permission.READ_CONTACTS),
        "calendar" to ("日历日程" to Manifest.permission.READ_CALENDAR),
        "sms" to ("短信" to Manifest.permission.READ_SMS)
    )
    private data class SourceRequest(val key: String, val nonce: String, val connectOnly: Boolean)
    private var pendingSource: SourceRequest? = null
    private fun reportLocalGrant(nonce: String, granted: Boolean) {
        webView.evaluateJavascript("window.__localGrant?.(" + JSONObject.quote(nonce) + "," + granted + ")", null)
    }
    private fun mobilePage() = webView.url?.substringBefore('?')?.substringBefore('#') == mobileUrl()
    private val sourcePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val (key, nonce, connectOnly) = pendingSource ?: return@registerForActivityResult
        pendingSource = null
        if (!mobilePage()) return@registerForActivityResult
        if (connectOnly) reportLocalGrant(nonce, granted)
        else if (granted) showSource(key,nonce)
        if (!granted) AlertDialog.Builder(this).setTitle("未获得读取权限")
            .setMessage(if (key == "sms") "系统或安装方式可能限制短信读取。也可以从短信应用复制内容，粘贴到输入框。" else "可以在系统设置中单独允许此项权限。")
            .setPositiveButton("系统设置") { _,_ -> AndroidBridge().openAppSettings() }
            .setNegativeButton("关闭",null).show()
    }

    private fun showSource(key:String,nonce:String) {
        val title = sources.getValue(key).first
        webView.evaluateJavascript("window.__localRefresh?.()",null)
        Thread {
            val result = runCatching { LocalRecords.read(contentResolver,key) }
            runOnUiThread {
                if (isDestroyed || isFinishing || !mobilePage()) return@runOnUiThread
                val rows = result.getOrNull()
                val dialog = AlertDialog.Builder(this).setTitle(title).setNegativeButton("关闭",null)
                if (rows.isNullOrEmpty()) {
                    dialog.setMessage(if (rows == null) "无法读取，请检查系统权限和设备支持情况。" else "暂无可选记录").show()
                    return@runOnUiThread
                }
                val list = android.widget.ListView(this)
                val search = android.widget.EditText(this).apply { hint = "搜索$title"; isSingleLine = true }
                val box = android.widget.LinearLayout(this).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    addView(search); addView(list)
                }
                val adapter = android.widget.ArrayAdapter(this,android.R.layout.simple_list_item_1,rows.toMutableList())
                list.adapter = adapter
                search.addTextChangedListener(object: android.text.TextWatcher {
                    override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int) {}
                    override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int) {}
                    override fun afterTextChanged(s:android.text.Editable?) {
                        adapter.clear()
                        adapter.addAll(rows.filter { it.contains(s.toString(),true) })
                    }
                })
                val picker = dialog.setView(box).show()
                list.setOnItemClickListener { _,_,index,_ ->
                    val item = adapter.getItem(index) ?: return@setOnItemClickListener
                    AlertDialog.Builder(this).setTitle("加入对话输入框？").setMessage(item)
                        .setNegativeButton("取消",null).setPositiveButton("加入") { _,_ ->
                            if (mobilePage() && devicePermissions.isPermissionGranted(sources.getValue(key).second)) {
                                webView.evaluateJavascript("window.__localInsert?.("+JSONObject.quote(nonce)+","+JSONObject.quote(item)+")",null)
                            }
                            picker.dismiss()
                        }.show()
                }
            }
        }.start()
    }

    inner class AndroidBridge {
        fun openPrivateDesktop() {
            runOnUiThread { if (mobilePage()) startActivity(Intent(this@MainActivity,PrivateDesktopActivity::class.java)) }
        }

        fun syncTakeoverNotices() {
            runOnUiThread { if (mobilePage()) refreshTakeoverNotices() }
        }

        fun openLocalApp(key: String) {
            runOnUiThread {
                if (!mobilePage() || isFinishing || isDestroyed) return@runOnUiThread
                val intent = when (key) {
                    "contacts" -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CONTACTS)
                    "calendar" -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR)
                    "sms" -> Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:"))
                    "email" -> Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
                    "dial" -> Intent(Intent.ACTION_DIAL, Uri.parse("tel:"))
                    else -> return@runOnUiThread
                }
                if (!tryLaunch(intent)) {
                    Toast.makeText(this@MainActivity, "没有可用的手机应用", Toast.LENGTH_SHORT).show()
                }
            }
        }

        fun newCalendarEvent() {
            runOnUiThread {
                if (!mobilePage() || isFinishing || isDestroyed) return@runOnUiThread
                val intent = Intent(Intent.ACTION_INSERT, android.provider.CalendarContract.Events.CONTENT_URI)
                try {
                    startActivity(intent)
                } catch (_: android.content.ActivityNotFoundException) {
                    android.widget.Toast.makeText(this@MainActivity, "请先安装支持新建日程的日历应用", android.widget.Toast.LENGTH_LONG).show()
                } catch (_: SecurityException) {
                    android.widget.Toast.makeText(this@MainActivity, "系统限制了打开日历，请检查应用设置", android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }

        fun localGranted(key:String):Boolean = sources[key]?.let { devicePermissions.isPermissionGranted(it.second) } ?: false

        fun pickLocal(key:String, nonce:String, connectOnly:Boolean = false) {
            val source = sources[key] ?: return
            runOnUiThread {
                if (!mobilePage() || pendingSource != null || nonce.length > 64) return@runOnUiThread
                if (devicePermissions.isPermissionGranted(source.second)) {
                    if (connectOnly) reportLocalGrant(nonce, true) else showSource(key,nonce)
                } else {
                    pendingSource = SourceRequest(key, nonce, connectOnly)
                    sourcePermission.launch(source.second)
                }
            }
        }

        fun setLandscape(enabled: Boolean) {
            runOnUiThread {
                requestedOrientation = if (enabled) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
                val ctrl = WindowInsetsControllerCompat(window, window.decorView)
                if (enabled) {
                    ctrl.systemBarsBehavior =
                        WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    ctrl.hide(WindowInsetsCompat.Type.systemBars())
                } else {
                    ctrl.show(WindowInsetsCompat.Type.systemBars())
                }
            }
        }

        fun setTheme(mode: String) {
            runOnUiThread {
                val isDark = mode == "dark"
                val bg = if (isDark) getColor(R.color.dark_canvas) else Color.WHITE
                window.statusBarColor = bg
                window.navigationBarColor = bg
                WindowInsetsControllerCompat(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !isDark
                    isAppearanceLightNavigationBars = !isDark
                }
            }
        }

        fun getPermissionsStatus(): String {
            return devicePermissions.buildPermissionsSnapshotJson()
        }

        fun requestPermission(key: String) {
            runOnUiThread {
                sequentialPermQueue.clear()
                requestSinglePermissionByKey(key, fromQueue = false)
            }
        }

        fun requestAllPermissions() {
            runOnUiThread { startSequentialPermissionRequest() }
        }

        fun openAppSettings() {
            runOnUiThread { openSystemAppSettings() }
        }
    }
}
