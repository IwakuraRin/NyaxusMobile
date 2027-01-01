package com.conecode.cloud.transport

import java.net.URI

// Accept the deployed server base or the same /mobile link opened in a browser.
internal fun mobileServerBase(address: String?): String? {
    val uri = runCatching { URI(address?.trim().orEmpty()) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase()
    if (scheme !in setOf("http", "https") || uri.host.isNullOrBlank() || uri.rawUserInfo != null ||
        uri.port == 0 || uri.port > 65535) return null
    if (scheme == "http" && !SecureTransport.debugLocal(uri.toString())) return null
    if (uri.rawQuery != null || uri.rawFragment != null) return null
    val prefix = uri.rawPath.orEmpty().trimEnd('/').removeSuffix("/mobile")
    return "$scheme://${uri.rawAuthority}$prefix"
}
