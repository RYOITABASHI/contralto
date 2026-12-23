package dev.contralto.app

import org.junit.Assert.assertEquals
import org.junit.Test

class LoadFloorTest {
    @Test fun theModelDecidesUnlessTheOwnerChose() {
        assertEquals(2800, BrainSettings.loadFloorMb(0, "lfm3-vl-2b"))
        assertEquals(2800, BrainSettings.loadFloorMb(0, "lfm3-1.7b"))
        assertEquals(3800, BrainSettings.loadFloorMb(0, "lfm3-vl-2b", images = true))
        assertEquals(3000, BrainSettings.loadFloorMb(3000, "lfm3-vl-2b", images = true)) // the owner's own value stays
        assertEquals(3500, BrainSettings.loadFloorMb(0, "sico-gui-4b"))
        // Earlier defaults were saved without being chosen.
        assertEquals(2800, BrainSettings.loadFloorMb(3500, "lfm3-vl-2b"))
        assertEquals(3500, BrainSettings.loadFloorMb(5120, "sico-gui-4b"))
        assertEquals(3000, BrainSettings.loadFloorMb(3000, "lfm3-vl-2b"))
        assertEquals(4200, BrainSettings.loadFloorMb(4200, "sico-gui-4b"))
    }
}
