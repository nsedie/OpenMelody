@file:Suppress("DEPRECATION")

package dev.openmelody.dsp

import android.media.audiofx.AudioEffect
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.DynamicsProcessing.Config
import android.media.audiofx.DynamicsProcessing.Eq
import android.media.audiofx.DynamicsProcessing.EqBand
import android.media.audiofx.DynamicsProcessing.Limiter
import android.media.audiofx.DynamicsProcessing.Mbc
import android.media.audiofx.DynamicsProcessing.MbcBand
import android.media.audiofx.Virtualizer
import android.os.SystemClock

/** Single-worker ownership keeps audio HAL calls off the UI thread. */
internal class SessionEngine {
    private val effects = mutableMapOf<Int, Chain>()
    private val retryAfter = mutableMapOf<Int, Long>()

    data class Report(val active: Boolean, val status: String)

    fun apply(ids: Set<Int>, settings: DspSettings, idle: String): Report {
        for (id in effects.keys.toList()) {
            if (id !in ids || effects[id]?.available() != true) effects.remove(id)?.close()
        }
        retryAfter.keys.retainAll(ids)
        if (ids.isEmpty()) return Report(false, idle)
        val response = Response(settings)
        for (id in ids) {
            // Route callbacks can arrive many times per second. Back off on a denied HAL.
            if ((retryAfter[id] ?: 0L) > SystemClock.elapsedRealtime()) continue
            val effect = effects[id] ?: attach(id, settings, response)
            if (effect == null) {
                retryAfter[id] = SystemClock.elapsedRealtime() + 30_000
                continue
            }
            effects[id] = effect
            retryAfter.remove(id)
            runCatching { effect.update(settings, response) }.onFailure {
                effects.remove(id)?.close()
                retryAfter[id] = SystemClock.elapsedRealtime() + 30_000
            }
        }
        if (effects.isEmpty()) {
            return Report(false, "Android denied this effect or another EQ controls the session.")
        }
        val bands = effects.values.minOf { it.bands }
        val detail = buildList {
            add(if (settings.global) "Global" else "Sessions " + effects.size + "/" + ids.size)
            add("$bands bands")
            if (settings.spatial && effects.values.any { !it.spatial }) add("Virtualizer unavailable")
        }
        return Report(true, detail.joinToString("  ·  "))
    }

    private fun attach(id: Int, s: DspSettings, r: Response): Chain? {
        for (count in intArrayOf(127, 64, 32, 16, 10, 6)) {
            var processor: DynamicsProcessing? = null
            try {
                val config = Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2,
                    true, count, true, 3, false, 0, true,
                )
                    .setInputGainByChannelIndex(0, r.inputDb(true))
                    .setInputGainByChannelIndex(1, r.inputDb(false))
                    .setPreEqByChannelIndex(0, equalizer(r, count, true))
                    .setPreEqByChannelIndex(1, equalizer(r, count, false))
                    .setMbcAllChannelsTo(compressor(s.night))
                    .setLimiterAllChannelsTo(limiter(s.ceiling))
                    .build()
                processor = DynamicsProcessing(0, id, config)
                if (!processor.hasControl()) {
                    processor.release()
                    return null
                }
                check(processor.config.preEqBandCount == count)
                check(processor.setEnabled(true) == AudioEffect.SUCCESS && processor.enabled)
                return Chain(id, processor, count, s)
            } catch (_: RuntimeException) {
                runCatching { processor?.release() }
            }
        }
        return null
    }

    private inner class Chain(
        private val session: Int,
        private val processor: DynamicsProcessing,
        val bands: Int,
        private var previous: DspSettings,
    ) {
        private var virtualizer: Virtualizer? = null
        private var spatialRequested = false
        val spatial get() = virtualizer != null

        fun available() = runCatching { processor.hasControl() && processor.enabled }.getOrDefault(false)

        fun update(s: DspSettings, r: Response) {
            if (previous != s) {
                val p = previous
                val curveChanged = p.profile != s.profile || p.bass != s.bass || p.treble != s.treble ||
                    p.correction != s.correction
                if (curveChanged || p.balance != s.balance || p.autoHeadroom != s.autoHeadroom) {
                    // Keep the lower preamp until the whole curve has been applied.
                    val old = Response(p)
                    val stereo = processor.channelCount >= 2
                    processor.setInputGainbyChannel(0, minOf(old.inputDb(true), r.inputDb(true)))
                    if (stereo) processor.setInputGainbyChannel(1, minOf(old.inputDb(false), r.inputDb(false)))
                    if (curveChanged) {
                        processor.setPreEqByChannelIndex(0, equalizer(r, bands, true))
                        if (stereo) processor.setPreEqByChannelIndex(1, equalizer(r, bands, false))
                    }
                    processor.setInputGainbyChannel(0, r.inputDb(true))
                    if (stereo) processor.setInputGainbyChannel(1, r.inputDb(false))
                }
                if (p.night != s.night) processor.setMbcAllChannelsTo(compressor(s.night))
                if (p.ceiling != s.ceiling) processor.setLimiterAllChannelsTo(limiter(s.ceiling))
                previous = s
            }
            if (s.spatial != spatialRequested) {
                spatialRequested = s.spatial
                virtualizer?.closeEffect()
                virtualizer = null
                if (s.spatial) {
                    var fx: Virtualizer? = null
                    try {
                        fx = Virtualizer(0, session)
                        check(fx.hasControl() && fx.strengthSupported)
                        fx.setStrength(150)
                        check(fx.setEnabled(true) == AudioEffect.SUCCESS)
                        virtualizer = fx
                    } catch (_: RuntimeException) {
                        fx?.closeEffect()
                    }
                }
            }
        }

        fun close() {
            virtualizer?.closeEffect()
            processor.closeEffect()
        }
    }

    private fun AudioEffect.closeEffect() {
        runCatching { if (hasControl()) setEnabled(false) }
        runCatching { release() }
    }

    private fun equalizer(response: Response, count: Int, left: Boolean) = Eq(true, true, count).apply {
        response.bands(count, left).forEachIndexed { index, point ->
            setBand(index, EqBand(true, point.hz.toFloat(), point.db.toFloat()))
        }
    }

    private fun compressor(night: Boolean) = Mbc(true, night, 3).apply {
        floatArrayOf(180f, 3200f, 20000f).forEachIndexed { i, edge ->
            setBand(i, MbcBand(true, edge, 8f, 180f, 2.5f, -24f, 6f, -90f, 1f, 0f, 0f))
        }
    }

    // Stereo-linked fast limiter. Android's compressor does not guarantee a true-peak ceiling.
    private fun limiter(ceiling: Float) = Limiter(true, true, 0, 0.1f, 80f, 1000f, ceiling, 0f)
}
