package dev.openmelody

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class NoiseTest {
    @Test fun boundedAndDistinctPcm() {
        val samples = Noise.entries.map { type ->
            val data = ShortArray(48000)
            NoiseStream(Random(8)).fill(type,data)
            assertTrue(data.any { it < 0 } && data.any { it > 0 })
            assertTrue(data.all { abs(it.toInt()) <= 7200 })
            data.contentHashCode()
        }
        assertEquals(4,samples.distinct().size)
    }
}
