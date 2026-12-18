package com.rfsentinel.app.util

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import com.rfsentinel.app.R

/**
 * Recorded sounds for the radar-detector sound style (res/raw): four alert effects and a
 * pulse of each for the proximity beeps. They go through a SoundPool (loaded once, ready before the first alert).
 */
object SoundClips {

    /** The four detector alert sounds and, for each, one of its pulses for the proximity beeps. */
    enum class Clip(val res: Int, val ms: Int) {
        EFFECT_1(R.raw.detector_effect_1, 2_950),
        EFFECT_2(R.raw.detector_effect_2, 2_950),
        EFFECT_3(R.raw.detector_effect_3, 2_950),
        EFFECT_4(R.raw.detector_effect_4, 3_800),
        TICK_1(R.raw.detector_tick_1, 75),
        TICK_2(R.raw.detector_tick_2, 70),
        TICK_3(R.raw.detector_tick_3, 90),
        TICK_4(R.raw.detector_tick_4, 125);

        companion object {
            fun effect(n: Int) = entries[(n - 1).coerceIn(0, 3)]
            fun tick(n: Int) = entries[4 + (n - 1).coerceIn(0, 3)]
        }
    }

    /** The clips loaded into one SoundPool, with the ids that finished loading. */
    private class Pool(val sound: SoundPool, val ids: Map<Clip, Int>, val ready: MutableSet<Int>)
    /** One pool per audio usage: a SoundPool's volume is fixed when it is built (the car's, the chosen phone volume). */
    private val pools = HashMap<Int, Pool>()
    private var previewPool: Pool? = null
    private var previewStream = 0

    /** Loads the clips (async); call early, e.g. when a scan starts. */
    @Synchronized
    fun preload(context: Context, attributes: AudioAttributes) { pool(context, attributes) }

    private fun pool(context: Context, attributes: AudioAttributes): Pool = pools.getOrPut(attributes.usage) {
        val p = SoundPool.Builder().setMaxStreams(2).setAudioAttributes(attributes).build()
        val ready = HashSet<Int>()
        p.setOnLoadCompleteListener { _, id, status -> if (status == 0) synchronized(this) { ready += id } }
        val app = context.applicationContext
        Pool(p, Clip.entries.associateWith { p.load(app, it.res, 1) }, ready)
    }

    /** Plays a clip at [gain] (0..1, the alerts volume); returns its length (ms), or 0 if it isn't loaded yet (caller falls back). */
    @Synchronized
    fun play(context: Context, attributes: AudioAttributes, clip: Clip, gain: Float = 1f): Int {
        val p = pool(context, attributes)
        val id = p.ids[clip] ?: return 0
        if (id !in p.ready) return 0
        val v = gain.coerceIn(0f, 1f)
        return if (p.sound.play(id, v, v, 1, 0, 1f) != 0) clip.ms else 0
    }

    /** A Settings preview: stops the previous preview first so two never overlap. */
    @Synchronized
    fun playPreview(context: Context, attributes: AudioAttributes, clip: Clip, gain: Float = 1f): Boolean {
        stopPreview()
        val p = pool(context, attributes)
        val id = p.ids[clip] ?: return false
        if (id !in p.ready) return false
        previewPool = p
        val v = gain.coerceIn(0f, 1f)
        previewStream = p.sound.play(id, v, v, 1, 0, 1f)
        return previewStream != 0
    }

    @Synchronized
    fun stopPreview() {
        if (previewStream != 0) previewPool?.sound?.stop(previewStream)
        previewStream = 0
    }
}
