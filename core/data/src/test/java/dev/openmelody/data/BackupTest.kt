package dev.openmelody.data

import org.junit.Assert.*
import org.junit.Test

class BackupTest {
    @Test fun settingsRoundTripAndUntrustedRulesFailClosed() {
        val source = Backup.Snapshot("{}", listOf(Preset("quiet", "{}")), listOf(Rule("Connected","DSP_ON")))
        val encoded = Backup.encode(source)
        assertEquals(source, Backup.decode(encoded))
        assertThrows(IllegalArgumentException::class.java) {
            Backup.decode(encoded.replace("DSP_ON","UNLISTED"))
        }
    }
}
