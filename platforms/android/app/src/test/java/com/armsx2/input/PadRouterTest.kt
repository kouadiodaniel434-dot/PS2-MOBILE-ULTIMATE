// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+

package com.armsx2.input

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PadRouterTest {
    @Test
    fun remotePlayerSlotCanBeReservedOnceAndReleased() {
        val multitapWasEnabled = PadRouter.multitapEnabled
        PadRouter.reset()
        PadRouter.multitapEnabled = true
        try {
            assertTrue(PadRouter.canReserveRemoteSlot(2))
            val token = checkNotNull(PadRouter.reserveRemoteSlot(2))
            assertTrue(PadRouter.isRemoteSlotReserved(2))
            assertFalse(PadRouter.canReserveRemoteSlot(2))
            assertTrue(PadRouter.reserveRemoteSlot(2) == null)

            PadRouter.releaseRemoteSlot(2, token)
            assertFalse(PadRouter.isRemoteSlotReserved(2))
            assertTrue(PadRouter.canReserveRemoteSlot(2))

            val olderToken = checkNotNull(PadRouter.reserveRemoteSlot(2))
            PadRouter.reset()
            val newerToken = checkNotNull(PadRouter.reserveRemoteSlot(2))
            PadRouter.releaseRemoteSlot(2, olderToken)
            assertTrue(PadRouter.isRemoteSlotReserved(2))
            PadRouter.releaseRemoteSlot(2, newerToken)
            assertFalse(PadRouter.isRemoteSlotReserved(2))
        } finally {
            PadRouter.reset()
            PadRouter.multitapEnabled = multitapWasEnabled
        }
    }
}
