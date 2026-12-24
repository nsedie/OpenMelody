package dev.openmelody

import dev.openmelody.transport.Mode
import org.junit.Assert.*
import org.junit.Test

class StartupTest {
    @Test fun defaultAndOldSimulatorSettingsUseClassic() {
        for (saved in listOf(null, "MOCK", "invalid", "CLASSIC")) assertEquals(Mode.CLASSIC, startupMode(saved))
        assertEquals(Mode.BLE, startupMode("BLE"))
        assertEquals(Mode.AUTO, startupMode("AUTO"))
    }

    @Test fun firstConnectionRequiresOneMatchOrThePreviouslyChosenPair() {
        assertNull(startupAddress(null, emptyList()))
        assertEquals("A", startupAddress(null, listOf("A")))
        assertNull(startupAddress(null, listOf("A","B")))
        assertEquals("B", startupAddress("B", listOf("A","B")))
        assertNull(startupAddress("B", listOf("A")))
    }
}
