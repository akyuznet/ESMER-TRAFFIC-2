package com.rfsentinel.app.util

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Synthesized alert beeps, played with the given audio attributes so the same
 * pattern works on the phone speaker and through the car. No sound file, no
 * dependence on the user's notification sound or notification volume.
 */
object Beeper {

    private const val RATE = 22_050
    private const val FREQ_HZ = 1_760.0
    private const val FADE_MS = 6

    /** (beep ms, pause ms) pairs. */
    fun pattern(beeps: Int, following: Boolean): List<Pair<Int, Int>> = when {
        following -> listOf(450 to 120, 130 to 120, 450 to 0)
        else -> List(beeps.coerceIn(1, 3)) { i -> 140 to if (i == beeps - 1) 0 else 110 }
    }

    /**
     * Milliseconds between proximity ticks (radar beeps and Locate): slow while faint, then
     * sharply faster up close, like a detector locking on. -95 dBm -> 1.3 s, -70 -> ~0.4 s,
     * -55 -> ~0.14 s, -45 dBm and closer -> 0.06 s.
     */
    fun tickIntervalMs(rssi: Int, slowestMs: Int = 1300): Long {
        val t = ((rssi + 95).coerceIn(0, 50) / 50.0).pow(1.4)
        return (slowestMs * (60.0 / slowestMs).pow(t)).toLong()
    }

    /**
     * A Locate vibration tap for a reading of [rssi]: (milliseconds, amplitude 1-255), longer and stronger as the signal
     * rises, so it can be felt growing on phones without amplitude control too. Never longer than half the fastest tick.
     */
    fun vibeTap(rssi: Int): Pair<Long, Int> {
        val t = (rssi + 95).coerceIn(0, 50) / 50.0
        return (12 + 18 * t).toLong() to (70 + 185 * t).toInt()
    }

    /** The radar beeps' slowest tick, at -95 dBm and fainter: far slower than Locate's, a faint device far away is barely a tick. */
    const val RADAR_SLOWEST_MS = 4_000

    /**
     * How long radar ticks go on after a packet with nothing more heard, that packet having come [gapMs] after the one
     * before: half as long again. A device heard steadily ticks without a break; one that stops being heard goes quiet
     * at once: after 0.3 s for a Bluetooth device advertising many times a second, 2.5 s at most (a USB WiFi adapter
     * reports every 2 s; the phone's own WiFi scan, far less often, gives one short run of ticks per scan).
     */
    fun tickFreshMs(gapMs: Long): Long = (gapMs.coerceIn(0L, 2_500L) * 3 / 2).coerceIn(300L, 2_500L)

    fun durationMs(pattern: List<Pair<Int, Int>>) = pattern.sumOf { it.first + it.second }

    // ---- Radar-detector sound style (synthesized, in the spirit of a dash radar detector) ----

    /** A tone that glides from [fromHz] to [toHz] over [ms], then [gapMs] of silence. */
    data class Tone(val ms: Int, val fromHz: Double, val toHz: Double = fromHz, val gapMs: Int = 0)

    /** Strong / following: fast high warble ("Ka" style). Probable: two-tone ("K"). Weak: slow single tone ("X"). */
    fun detectorAlert(strength: Int): List<Tone> = when {
        strength >= 3 -> List(5) { listOf(Tone(50, 2600.0, 3500.0, 10), Tone(50, 3500.0, 2600.0, 40)) }.flatten()
        strength == 2 -> List(3) { listOf(Tone(90, 1450.0, gapMs = 25), Tone(90, 1050.0, gapMs = 110)) }.flatten()
        else -> List(2) { Tone(170, 900.0, gapMs = 150) }
    }

    /** One radar-mode tick: a short rising chirp. */
    val detectorTick = listOf(Tone(45, 2500.0, 3300.0))

    /** Power-on: a rising sweep and two confirmation blips. */
    val detectorStartup = listOf(Tone(380, 500.0, 2600.0, 70), Tone(90, 2200.0, gapMs = 50), Tone(90, 3000.0))

    fun toneDurationMs(tones: List<Tone>) = tones.sumOf { it.ms + it.gapMs }

    /**
     * The close warning ([com.rfsentinel.app.limits.CloseWarning]): a fast hi-lo siren in three bursts, brighter
     * (with odd harmonics) and louder than any other alert, so it can't be mistaken for one.
     */
    val urgentAlarm: List<Tone> = List(3) { burst ->
        List(3) { i -> listOf(Tone(110, 1500.0, gapMs = 8), Tone(110, 1000.0, gapMs = if (i == 2 && burst < 2) 140 else 8)) }.flatten()
    }.flatten()

    private val BRIGHT_PEAK = kotlin.math.tanh(2.5)

    /**
     * Plays [urgentAlarm] at full level, made louder still by [boostMb] millibels where the phone allows it. [gain] (0..1,
     * the critical alerts volume) turns down the sound and the boost together: the boost's limiter would otherwise make
     * up most of a cut in the sound alone.
     */
    fun playUrgent(attributes: AudioAttributes, boostMb: Int = 900, gain: Float = 1f): Int =
        playPcm(attributes, tonePcm(urgentAlarm, level = 0.98, bright = true), toneDurationMs(urgentAlarm),
            (boostMb * gain.coerceIn(0f, 1f)).toInt(), gain)

    /**
     * 16-bit mono PCM for a tone list, phase-continuous through each glide (pure; unit-tested). [bright] adds odd
     * harmonics (a harder, more piercing tone).
     */
    fun tonePcm(tones: List<Tone>, level: Double = 0.8, bright: Boolean = false): ShortArray {
        val out = ShortArray(toneDurationMs(tones) * RATE / 1000)
        var pos = 0
        val fade = FADE_MS * RATE / 1000
        for (t in tones) {
            val n = t.ms * RATE / 1000
            var phase = 0.0
            for (i in 0 until n) {
                val f = t.fromHz + (t.toHz - t.fromHz) * i / n
                phase += 2 * PI * f / RATE
                val env = min(1.0, min(i, n - 1 - i).toDouble() / fade)
                // Bright: a soft-clipped, nearly square wave - full peak, far more energy (loudness) than a sine.
                val v = if (bright) kotlin.math.tanh(2.5 * sin(phase)) / BRIGHT_PEAK else sin(phase)
                if (pos + i < out.size) out[pos + i] = (v * env * level * Short.MAX_VALUE).toInt().toShort()
            }
            pos += n + t.gapMs * RATE / 1000
        }
        return out
    }

    // ---- Calm alert sounds (Settings > Alert sound style) ----

    const val STYLE_CLASSIC = 0
    const val STYLE_NONE = 6
    val STYLE_NAMES = arrayOf(
        "Classic (beeps, or the radar-detector effect)", "Soft chime", "Gentle bell", "Warm two-tone",
        "Marimba", "Soft ping", "No sound (voice and vibration only)"
    )
    const val STYLE_COUNT = 7

    /**
     * One struck note, like a chime or a mallet: starts at [atMs], lasts [ms], fading away with time constant
     * [decayMs]. [overtones]: (frequency ratio, level) partials that give it a bell or wood colour.
     */
    data class Note(val atMs: Int, val hz: Double, val ms: Int, val decayMs: Double, val overtones: List<Pair<Double, Double>> = emptyList())

    /** The notes of a calm style, the same for every alert strength: softer and lower than the beeps, no sharp attack. */
    fun calmNotes(style: Int): List<Note> = when (style) {
        // E6 then C6, like a doorbell chime.
        1 -> listOf(Note(0, 1318.5, 750, 280.0, listOf(2.0 to 0.2)), Note(230, 1046.5, 950, 340.0, listOf(2.0 to 0.2)))
        // One bell stroke with its inharmonic partials.
        2 -> listOf(Note(0, 880.0, 1500, 480.0, listOf(2.76 to 0.25, 5.4 to 0.08)))
        // Two low, soft, almost-sustained tones rising a third.
        3 -> listOf(Note(0, 440.0, 380, 1200.0), Note(430, 554.4, 520, 1200.0))
        // C-E-G on a wooden bar.
        4 -> listOf(Note(0, 523.3, 380, 110.0, listOf(4.0 to 0.15)), Note(140, 659.3, 380, 110.0, listOf(4.0 to 0.15)),
            Note(280, 784.0, 550, 150.0, listOf(4.0 to 0.15)))
        // One short, quiet ping.
        5 -> listOf(Note(0, 1568.0, 520, 150.0, listOf(2.0 to 0.1)))
        else -> emptyList()
    }

    private fun calmOnce(style: Int) = calmNotes(style).maxOfOrNull { it.atMs + it.ms } ?: 0

    /** How long a calm style plays; a following alert plays it twice. */
    fun calmDurationMs(style: Int, following: Boolean = false): Int {
        val once = calmOnce(style)
        return if (following && once > 0) once * 2 + 150 else once
    }

    /** 16-bit mono PCM for a calm style (pure; unit-tested): soft 8 ms attack, exponential fade, 25 ms release. */
    fun calmPcm(style: Int, following: Boolean = false): ShortArray {
        val once = calmOnce(style)
        val notes = calmNotes(style).let { n -> if (following && once > 0) n + n.map { it.copy(atMs = it.atMs + once + 150) } else n }
        val mix = DoubleArray(calmDurationMs(style, following) * RATE / 1000)
        val attack = 8 * RATE / 1000
        val release = 25 * RATE / 1000
        for (note in notes) {
            val start = note.atMs * RATE / 1000
            val n = note.ms * RATE / 1000
            val norm = 1.0 + note.overtones.sumOf { it.second }
            for (i in 0 until n) {
                if (start + i >= mix.size) break
                val t = i.toDouble() / RATE
                var v = sin(2 * PI * note.hz * t)
                for ((ratio, level) in note.overtones) v += level * sin(2 * PI * note.hz * ratio * t) * kotlin.math.exp(-t * 1000 / (note.decayMs / 2))
                val env = min(1.0, i.toDouble() / attack) * min(1.0, (n - 1 - i).toDouble() / release) * kotlin.math.exp(-t * 1000 / note.decayMs)
                mix[start + i] += v / norm * env
            }
        }
        val peak = mix.maxOfOrNull { kotlin.math.abs(it) }?.coerceAtLeast(1.0) ?: 1.0
        return ShortArray(mix.size) { (mix[it] / peak * CALM_LEVEL * Short.MAX_VALUE).toInt().toShort() }
    }

    /** Calm sounds peak lower than the beeps' 0.8. */
    private const val CALM_LEVEL = 0.6

    fun playCalm(attributes: AudioAttributes, style: Int, following: Boolean = false, gain: Float = 1f): Int =
        playPcm(attributes, calmPcm(style, following), calmDurationMs(style, following), gain = gain)

    fun playTones(attributes: AudioAttributes, tones: List<Tone>, gain: Float = 1f): Int =
        playPcm(attributes, tonePcm(tones), toneDurationMs(tones), gain = gain)

    /** 16-bit mono PCM for a pattern (pure; unit-tested). */
    fun pcm(pattern: List<Pair<Int, Int>>): ShortArray {
        val out = ShortArray(durationMs(pattern) * RATE / 1000)
        var pos = 0
        val fade = FADE_MS * RATE / 1000
        for ((on, off) in pattern) {
            val n = on * RATE / 1000
            for (i in 0 until n) {
                // Short fade in/out so the beep doesn't click.
                val env = min(1.0, min(i, n - 1 - i).toDouble() / fade)
                out[pos + i] = (sin(2 * PI * FREQ_HZ * i / RATE) * env * 0.8 * Short.MAX_VALUE).toInt().toShort()
            }
            pos += n + off * RATE / 1000
        }
        return out
    }

    /** Plays the pattern at [gain] (0..1, the alerts volume); returns how long it lasts (ms), or 0 if audio failed. */
    fun play(attributes: AudioAttributes, pattern: List<Pair<Int, Int>>, gain: Float = 1f): Int =
        playPcm(attributes, pcm(pattern), durationMs(pattern), gain = gain)

    private fun playPcm(attributes: AudioAttributes, data: ShortArray, ms: Int, boostMb: Int = 0, gain: Float = 1f): Int {
        return try {
            val track = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(data.size * 2)
                .build()
            track.write(data, 0, data.size)
            // The normal or critical alerts volume (Settings › Alerts): a share of the volume this usage follows.
            if (gain < 1f) track.setVolume(gain.coerceIn(0f, 1f))
            val louder = if (boostMb > 0) runCatching {
                android.media.audiofx.LoudnessEnhancer(track.audioSessionId).apply { setTargetGain(boostMb); enabled = true }
            }.getOrNull() else null
            track.play()
            Handler(Looper.getMainLooper()).postDelayed({ runCatching { louder?.release() }; runCatching { track.release() } }, ms + 300L)
            ms
        } catch (e: Exception) {
            0
        }
    }
}
