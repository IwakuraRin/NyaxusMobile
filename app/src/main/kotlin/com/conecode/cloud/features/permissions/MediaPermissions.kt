package com.conecode.cloud.features.permissions

import android.webkit.PermissionRequest
import java.net.URI

internal fun sameMediaOrigin(server: String, source: String): Boolean {
    val base = runCatching { URI(server) }.getOrNull() ?: return false
    val origin = runCatching { URI(source) }.getOrNull() ?: return false
    fun port(uri: URI) = if (uri.port != -1) uri.port else if (uri.scheme == "https") 443 else 80
    return base.scheme in setOf("https", "http") && base.host != null && origin.rawUserInfo == null &&
        origin.host.equals(base.host, ignoreCase = true) && origin.scheme == base.scheme && port(origin) == port(base)
}

internal fun allowedMediaResources(resources: Array<String>, camera: Boolean, microphone: Boolean): Array<String> =
    resources.filter {
        when (it) {
            PermissionRequest.RESOURCE_VIDEO_CAPTURE -> camera
            PermissionRequest.RESOURCE_AUDIO_CAPTURE -> microphone
            else -> false
        }
    }.toTypedArray()
