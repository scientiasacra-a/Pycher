package com.pycher.data.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppDnsTest {
    @Test
    fun `provider names round trip and unknown defaults to system`() {
        DnsProvider.entries.forEach { assertEquals(it, DnsProvider.fromName(it.name)) }
        assertEquals(DnsProvider.SYSTEM, DnsProvider.fromName("missing"))
        assertEquals(DnsProvider.SYSTEM, DnsProvider.fromName(null))
    }

    @Test
    fun `encrypted providers have numeric bootstrap addresses`() {
        DnsProvider.entries.filter { it != DnsProvider.SYSTEM }.forEach { provider ->
            assertTrue(provider.dohUrl!!.startsWith("https://"))
            assertTrue(provider.bootstrapIps.isNotEmpty())
            provider.bootstrapIps.forEach { ip -> assertTrue(ip.matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}"))) }
        }
    }
}
