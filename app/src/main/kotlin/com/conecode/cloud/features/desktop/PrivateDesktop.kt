package com.conecode.cloud.features.desktop

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.conecode.cloud.transport.DeviceIdentity
import com.conecode.cloud.transport.readBoundedLine
import java.io.Closeable
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.TrustManagerFactory
import org.json.JSONObject

internal class DesktopPairing(val data: JSONObject) {
    val origin = URI(data.getString("origin")).also {
        require(it.scheme == "https" && it.host != null && it.userInfo == null && it.rawPath.isNullOrEmpty() &&
            it.rawQuery == null && it.rawFragment == null && (it.port == -1 || it.port in 1..65535))
    }
    val certificate = CertificateFactory.getInstance("X.509").generateCertificate(
        data.getString("guestCertificate").byteInputStream()) as X509Certificate
    private fun fingerprint(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    val guestFingerprint = fingerprint(certificate.publicKey.encoded)
    private val identity = URI("https://guest-" + guestFingerprint.take(32) + ".invalid")
    val deviceFingerprint = fingerprint(DeviceIdentity.forOrigin(identity).certificate.publicKey.encoded)
    val socketFactory = run {
        val trust = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null); setCertificateEntry("guest",certificate) }
        val tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trust) }
        val trusted = tm.trustManagers.filterIsInstance<javax.net.ssl.X509TrustManager>().single()
        val pinned = object : javax.net.ssl.X509TrustManager by trusted {
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                trusted.checkServerTrusted(chain,authType)
                if (chain.isEmpty() || !MessageDigest.isEqual(chain[0].publicKey.encoded,certificate.publicKey.encoded)) {
                    throw java.security.cert.CertificateException("受控端公钥与配对记录不符")
                }
                chain[0].checkValidity()
            }
        }
        DeviceIdentity.socketFactory(identity,arrayOf(pinned))
    }
}

internal data class DesktopFrame(val image: Bitmap, val session: String, val frame: String, val next: Long, val permissions: Set<String>)

internal class PrivateDesktop(private val context: android.content.Context, private val pair: DesktopPairing): Closeable {
    private val folder = File(context.cacheDir, "desktop-" + java.util.UUID.randomUUID())
    @Volatile private var child: Process? = null
    @Volatile private var closed = false
    private lateinit var proxy: Proxy
    fun connect() {
        synchronized(this) {
            check(!closed && child == null && folder.mkdir())
            val ca = File(folder,"guest.pem").apply { writeText(pair.data.getString("guestCertificate")) }
            val route = File(folder,"route.json").apply { writeText(pair.data.getJSONObject("relay").toString()) }
            val port = if (pair.origin.port == -1) 443 else pair.origin.port
            child = ProcessBuilder(File(context.applicationInfo.nativeLibraryDir,"libconeproxy.so").path,
                "-authority",pair.origin.host + ":" + port,"-ca",ca.path,"-relay-config",route.path)
                .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        }
        val port = child?.inputStream?.bufferedReader()?.readLine()?.toIntOrNull()
        require(port != null && port in 1..65535) { "中继连接失败" }
        proxy = Proxy(Proxy.Type.HTTP,InetSocketAddress("127.0.0.1",port))
    }
    private fun open(path: String): HttpsURLConnection {
        check(!closed)
        return (URL(pair.origin.toString()+path).openConnection(proxy) as HttpsURLConnection).apply {
            sslSocketFactory = pair.socketFactory
            instanceFollowRedirects = false
            useCaches = false
            connectTimeout = 8000
            readTimeout = 12000
        }
    }
    fun frame(): DesktopFrame {
        val c = open("/frame")
        try {
            check(c.responseCode == 200) { "获取画面失败（${c.responseCode}）" }
            val jpeg = c.inputStream.use { input ->
                val result = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16384)
                while (true) {
                    val count = input.read(buf)
                    if (count < 0) break
                    check(result.size() + count <= 4 * 1024 * 1024)
                    result.write(buf,0,count)
                }
                result.toByteArray()
            }
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpeg,0,jpeg.size,opts)
            check(opts.outWidth == 1280 && opts.outHeight == 720)
            val bitmap = requireNotNull(BitmapFactory.decodeByteArray(jpeg,0,jpeg.size))
            return DesktopFrame(bitmap, requireNotNull(c.getHeaderField("X-Cone-Session")),
                requireNotNull(c.getHeaderField("X-Cone-Frame")), c.getHeaderField("X-Cone-Next").toLong(),
                c.getHeaderField("X-Cone-Permissions").orEmpty().split(",").toSet())
        } finally { c.disconnect() }
    }
    fun click(frame: DesktopFrame,x: Int,y: Int): Long {
        val c = open("/click")
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type","application/json")
            val body = JSONObject().put("session",frame.session).put("frame",frame.frame).put("seq",frame.next)
                .put("x",x).put("y",y).toString().toByteArray()
            c.setFixedLengthStreamingMode(body.size)
            c.outputStream.use { it.write(body) }
            check(c.responseCode == 200) { "点击被拒绝（${c.responseCode}）" }
            val response = JSONObject(c.inputStream.use { it.readBoundedLine(16 * 1024) })
            check(response.getBoolean("Applied") && response.getString("Session")==frame.session && response.getLong("Seq")==frame.next)
            return frame.next
        } finally { c.disconnect() }
    }
    fun shared(path: String,session: String): HttpsURLConnection = open(path).apply {
        setRequestProperty("X-Cone-Session",session)
    }
    fun sendText(session:String,text:String) {
        val bytes=text.toByteArray()
        require(bytes.size<=65536) { "剪贴板超过 64 KiB" }
        val c=shared("/clipboard",session)
        try {
            c.requestMethod="PUT";c.doOutput=true;c.setFixedLengthStreamingMode(bytes.size)
            c.setRequestProperty("Content-Type","text/plain; charset=utf-8")
            c.outputStream.use { it.write(bytes) }
            check(c.responseCode==204) { "guest 拒绝写入剪贴板" }
        } finally {c.disconnect()}
    }
    fun receiveText(session:String):String {
        val c=shared("/clipboard",session)
        try {
            check(c.responseCode==200) { "guest 没有可共享文本或未授权" }
            return c.inputStream.use { input ->
                val output=java.io.ByteArrayOutputStream()
                val buf=ByteArray(4096)
                while(true){val n=input.read(buf);if(n<0)break;require(output.size()+n<=65536);output.write(buf,0,n)}
                output.toString("UTF-8")
            }
        } finally {c.disconnect()}
    }
    @Synchronized override fun close() {
        closed = true
        child?.destroy()
        folder.deleteRecursively()
    }
}
