package com.shadow.life

import java.net.URI
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IssuerOriginTest {
    @Test fun revocationAcceptsOnlyTheConfiguredHttpsOrigin() {
        val issuer = URI("https://id.example.com/issuer")
        assertTrue(sameIssuerOrigin(URI("https://ID.example.com:443/revoke"), issuer))
        for (address in listOf("http://id.example.com/revoke", "https://other.example.com/revoke",
            "https://id.example.com:9443/revoke", "https://user@id.example.com/revoke",
            "https://id.example.com/revoke#fragment", "/revoke")) {
            assertFalse(address, sameIssuerOrigin(URI(address), issuer))
        }
    }
}
