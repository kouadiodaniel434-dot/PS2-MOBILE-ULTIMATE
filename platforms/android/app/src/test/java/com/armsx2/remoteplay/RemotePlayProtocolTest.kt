// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+

package com.armsx2.remoteplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemotePlayProtocolTest {
    @Test
    fun assignedPlayersUseTheirUnifiedPadSlots() {
        assertEquals(1, RemotePlayProtocol.portForPlayerNumber(2))
        assertEquals(2, RemotePlayProtocol.portForPlayerNumber(3))
        assertEquals(3, RemotePlayProtocol.portForPlayerNumber(4))
        assertNull(RemotePlayProtocol.portForPlayerNumber(1))
        assertNull(RemotePlayProtocol.portForPlayerNumber(5))
    }

    @Test
    fun playerCountAndMultitapLimitAssignableRemotePlayers() {
        assertTrue(RemotePlayProtocol.isPlayerNumberEnabled(2, 2, multitapEnabled = false))
        assertFalse(RemotePlayProtocol.isPlayerNumberEnabled(3, 2, multitapEnabled = true))
        assertFalse(RemotePlayProtocol.isPlayerNumberEnabled(3, 3, multitapEnabled = false))
        assertTrue(RemotePlayProtocol.isPlayerNumberEnabled(3, 3, multitapEnabled = true))
        assertFalse(RemotePlayProtocol.isPlayerNumberEnabled(4, 3, multitapEnabled = true))
        assertTrue(RemotePlayProtocol.isPlayerNumberEnabled(4, 4, multitapEnabled = true))
        assertFalse(RemotePlayProtocol.isPlayerNumberEnabled(4, 5, multitapEnabled = true))
    }

    @Test
    fun controllerOnlyModeIsExplicitAndDoesNotApplyToTvOrLegacyClients() {
        assertTrue(RemotePlayProtocol.isControllerOnlyRole("controller", controllerOnlyRequested = true))
        assertFalse(RemotePlayProtocol.isControllerOnlyRole("controller", controllerOnlyRequested = false))
        assertFalse(RemotePlayProtocol.isControllerOnlyRole("tv", controllerOnlyRequested = true))
        assertFalse(RemotePlayProtocol.isControllerOnlyRole("", controllerOnlyRequested = true))
    }

    @Test
    fun localSessionPinMustContainExactlySixDigits() {
        assertEquals("004217", RemotePlayProtocol.normalizeLocalPin("004217"))
        assertNull(RemotePlayProtocol.normalizeLocalPin("4217"))
        assertNull(RemotePlayProtocol.normalizeLocalPin("00421a"))
        assertNull(RemotePlayProtocol.normalizeLocalPin("0000000"))
    }

    @Test
    fun localSessionProofAuthenticatesAgainstFreshChallengeWithoutSendingPin() {
        val challenge = RemotePlayProtocol.newLocalPinChallenge()
        val proof = checkNotNull(RemotePlayProtocol.localPinProof("004217", challenge))

        assertTrue(RemotePlayProtocol.verifyLocalPinProof("004217", challenge, proof))
        assertFalse(RemotePlayProtocol.verifyLocalPinProof("004218", challenge, proof))
        assertFalse(RemotePlayProtocol.verifyLocalPinProof("004217", "invalid", proof))
    }

    @Test
    fun rumbleCarriesPlayerAssignmentAndReadsLegacyPackets() {
        val current = RemotePlayProtocol.decodeRumble(
            RemotePlayProtocol.encodeRumble(seq = 9, large = 120, small = 60, paused = true, playerNumber = 4),
        )
        assertEquals(RemotePlayProtocol.Rumble(9, 120, 60, paused = true, playerNumber = 4), current)

        val legacyPacket = RemotePlayProtocol.encodeRumble(9, 120, 60, paused = true, playerNumber = 4)
            .apply { limit(8) }
        val legacy = RemotePlayProtocol.decodeRumble(legacyPacket)
        assertEquals(2, legacy?.playerNumber)
    }
}
