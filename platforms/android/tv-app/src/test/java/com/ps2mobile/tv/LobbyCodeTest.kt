package com.ps2mobile.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LobbyCodeTest {
    @Test
    fun normalizeAcceptsReadableCode() {
        assertEquals("K7M2QX", LobbyClient.normalize("k7m-2qx"))
    }

    @Test
    fun normalizeRejectsAmbiguousCharacters() {
        assertNull(LobbyClient.normalize("K7M0OX"))
    }
}
