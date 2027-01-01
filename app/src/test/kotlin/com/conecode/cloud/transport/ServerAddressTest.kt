package com.conecode.cloud.transport

import com.conecode.cloud.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerAddressTest {
    @Test fun acceptsServerRootAndBrowserLinkWithDeploymentPrefix() {
        assertEquals("https://example.org", mobileServerBase(" https://example.org/mobile/ "))
        assertEquals("https://example.org:8443/cone", mobileServerBase("https://example.org:8443/cone/mobile"))
        assertEquals("https://example.org/cone", mobileServerBase("https://example.org/cone/"))
    }

    @Test fun rejectsNonServersAndLinksWithPrivateParameters() {
        for (address in listOf(null, "", "file:///mobile", "https://", "http://example.org",
            "https://user@example.org", "https://example.org:0", "https://example.org:65536",
            "https://example.org/mobile?session=abc", "https://example.org/mobile#section")) {
            assertNull(address, mobileServerBase(address))
        }
    }

    @Test fun localHttpIsRestrictedToDebugBuilds() {
        for (host in listOf("localhost", "127.0.0.1", "10.0.2.2")) {
            val base = "http://$host:8787"
            assertEquals(if (BuildConfig.DEBUG) base else null, mobileServerBase("$base/mobile"))
        }
        assertNull(mobileServerBase("http://localhost.example.org"))
    }
}
