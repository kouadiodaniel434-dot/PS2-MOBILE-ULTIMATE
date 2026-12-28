package com.ps2mobile.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TvHostAddressTest {
    @Test
    fun parsesHostWithDefaultAndExplicitPorts() {
        assertEquals("192.168.1.10" to TvReceiverSession.PORT, parseTvHostAddress("192.168.1.10"))
        assertEquals("ps2-host.local" to 40000, parseTvHostAddress("ps2-host.local:40000"))
    }

    @Test
    fun parsesBracketedIpv6AndRawIpv6() {
        assertEquals("fe80::1" to 40000, parseTvHostAddress("[fe80::1]:40000"))
        assertEquals("2001:db8::1" to TvReceiverSession.PORT, parseTvHostAddress("2001:db8::1"))
    }

    @Test
    fun rejectsMalformedAddressAndPort() {
        assertNull(parseTvHostAddress(""))
        assertNull(parseTvHostAddress(":38433"))
        assertNull(parseTvHostAddress("192.168.1.10:70000"))
        assertNull(parseTvHostAddress("[fe80::1]junk"))
    }
}
