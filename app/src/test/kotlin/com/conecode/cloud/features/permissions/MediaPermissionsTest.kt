package com.conecode.cloud.features.permissions

import android.webkit.PermissionRequest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaPermissionsTest {
    @Test fun requiresMatchingSchemeHostAndPort() {
        val server = "https://example.org/prefix"
        assertTrue(sameMediaOrigin(server, "https://EXAMPLE.org:443"))
        for (origin in listOf("https://other.org", "https://example.org:8443",
            "http://example.org:443", "https://user@example.org", "invalid origin")) {
            assertFalse(origin, sameMediaOrigin(server, origin))
        }
    }

    @Test fun grantsOnlyTheRequestedAndApprovedMedia() {
        val audio = PermissionRequest.RESOURCE_AUDIO_CAPTURE
        val video = PermissionRequest.RESOURCE_VIDEO_CAPTURE
        val requested = arrayOf(audio, "unknown", video)
        assertArrayEquals(arrayOf(audio), allowedMediaResources(requested, camera = false, microphone = true))
        assertArrayEquals(arrayOf(video), allowedMediaResources(requested, camera = true, microphone = false))
        assertArrayEquals(emptyArray<String>(), allowedMediaResources(arrayOf(video), camera = false, microphone = true))
    }
}
