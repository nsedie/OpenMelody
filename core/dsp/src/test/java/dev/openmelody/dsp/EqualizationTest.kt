package dev.openmelody.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class EqualizationTest {
    @Test fun independentlyEvaluatedComplexResponseAt48kHz() {
        // Reference computed by evaluating complex z^-1 and z^-2 directly.
        val samples = mapOf(
            56 to 1.0682391689732644, 197 to -3.204876700400196,
            1020 to -6.36102031612587, 2217 to 5.760658363599304,
            7923 to 5.843439614870589, 10000 to 6.523567718422568,
        )
        val elite = Profile.elite
        assertEquals(10, elite.filters.size)
        assertEquals(-6.4, elite.preamp, 0.0)
        samples.forEach { (hz, expected) ->
            assertEquals(hz.toString(), expected, elite.gain(hz.toDouble()), 1e-8)
        }
    }

    @Test fun trimsApplyAsIndependentShelves() {
        val flat = DspSettings(profile = Profile("Flat", 0.0), bass = 12f, treble = -6f)
        val response = Response(flat)
        assertEquals(12.0, response.gain(0.0), 1e-8)
        assertEquals(-6.0, response.gain(24000.0), 1e-8)
        assertEquals(6.0, response.gain(105.0), 1e-3)
        assertEquals(-3.0, response.gain(8000.0), 1e-3)
    }

    @Test fun autoHeadroomAndBalanceOnlyAttenuate() {
        val settings = DspSettings(balance = 0.5f)
        val response = Response(settings)
        assertEquals(-6.6, response.preamp, 1e-8)
        assertEquals(-6.4, Response(settings.copy(autoHeadroom = false)).preamp, 0.0)
        assertEquals(-6.02f, response.inputDb(true) - response.inputDb(false), 0.01f)
        val boosted = Response(settings.copy(bass = 12f, treble = 12f))
        for (hz in 20..20000 step 10) {
            assertTrue(boosted.preamp + boosted.gain(hz.toDouble()) <= 0.0001)
        }
    }

    @Test fun targetBandsAndHardwareApproximation() {
        val response = Response(DspSettings())
        for (n in listOf(6, 16, 64, 127)) {
            val bands = response.bands(n)
            assertEquals(n, bands.size)
            assertTrue(bands.zipWithNext().all { (a, b) -> a.hz < b.hz })
            assertEquals(20000.0, bands.last().hz, 0.0)
            assertEquals(Profile.elite.gain(20.0), bands.first().db, 1e-8)
        }
        assertEquals(6, response.mirror().size)
        assertTrue(response.mirror().all { it in -6f..6f })
    }

    @Test fun earSpecificOffsetUsesSharedHeadroomAndStaysOffHardware() {
        val c = EarCorrection(true, left = listOf(0f, 1f, 2f, 3f, 4f, 5f))
        val settings = DspSettings(profile = Profile("Flat", 0.0), correction = c)
        val r = Response(settings)
        assertEquals(2.0, r.gain(1000.0, left = true), 1e-8)
        assertEquals(0.0, r.gain(1000.0, left = false), 1e-8)
        assertEquals(-5.0, r.preamp, 1e-8)
        assertEquals(5.0, r.bands(127, true).last().db, 1e-8)
        assertEquals(0.0, r.bands(127, false).last().db, 1e-8)
        assertTrue(r.mirror().all { it == 0f })
        assertEquals(settings, DspSettings.fromJson(settings.toJson()))
    }

    @Test fun profileInterchangeAndSettingsBackup() {
        val elite = Profile.elite
        assertEquals(elite, ProfileFiles.parse(ProfileFiles.apo(elite), elite.name))
        val graphic = ProfileFiles.parse(ProfileFiles.graphic(elite))
        assertEquals(127, graphic.points.size)
        assertEquals(20.0, graphic.points.first().hz, 0.0)
        assertEquals(19871.0, graphic.points.last().hz, 0.0)
        for (p in graphic.points) {
            assertEquals(elite.gain(p.hz) + elite.preamp, graphic.gain(p.hz), 0.000051)
        }
        val s = DspSettings(true, true, graphic, -6f, 12f, false, -2.5f, 0.22f, true, true)
        assertEquals(s, DspSettings.fromJson(s.toJson()))
        assertEquals(DspSettings(), DspSettings.fromJson(DspSettings().toJson()))
    }

    @Test fun importAcceptsCommentsDisabledFiltersAndLogFrequencyInterpolation() {
        val p = ProfileFiles.parse(
            "\uFEFF# profile\r\npreamp: -1 dB # safe\r\nFilter 1: OFF PK\r\nGraphicEQ: 100 -4; 10000 6;"
        )
        assertEquals(-1.0, p.preamp, 0.0)
        assertEquals(1.0, p.gain(1000.0), 1e-8)
        assertEquals(-4.0, p.gain(20.0), 0.0)
        assertEquals(6.0, p.gain(20000.0), 0.0)
    }

    @Test fun rejectInvalidAndUnsupportedData() {
        for (text in listOf(
            "", "GraphicEQ: 100 1; 90 3", "GraphicEQ: 100 1; 100 2", "Preamp: NaN dB",
            "Preamp: 1e100 dB", "Filter 1: ON PK Fc 10 Hz Gain 1 dB Q 0", "Include: ../file",
            "GraphicEQ: 10 0; inf 3", "Preamp: 1 dB\nPreamp: 0 dB", "#".repeat(ProfileFiles.limit + 1),
        )) {
            assertThrows(IllegalArgumentException::class.java) { ProfileFiles.parse(text) }
        }
        assertThrows(IllegalArgumentException::class.java) { DspSettings(ceiling = 0f) }
        assertThrows(IllegalArgumentException::class.java) { DspSettings(balance = Float.NaN) }
    }
}
