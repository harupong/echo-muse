package jp.nuits.echomuse.wakeword

/**
 * How loud the room is while no one speaks: the level that a tenth of the last five seconds stayed below. Speech has
 * enough gaps to leave it alone, a fan that keeps running raises it, and it falls again half a second after the fan stops.
 */
class NoiseFloor {
    // Starts as if the room had been quiet, so that speech right after the start is not taken for its noise.
    private val levels = DoubleArray(WINDOW_FRAMES) { INITIAL_RMS }
    private var next = 0

    var rms = INITIAL_RMS
        private set

    /** The level from which on a frame may be speech. */
    val speechThreshold: Double get() = (rms * SPEECH_OVER_NOISE).coerceIn(MIN_THRESHOLD_RMS, MAX_THRESHOLD_RMS)

    /** The level of every frame of 40 ms; a muted microphone's zeros tell nothing about the room. */
    fun observe(frameRms: Double) {
        if (frameRms <= 0.0) return
        levels[next] = frameRms
        next = (next + 1) % levels.size
        rms = levels.sortedArray()[levels.size / 10]
    }

    private companion object {
        const val WINDOW_FRAMES = 125
        val INITIAL_RMS = WakeVadGate.rmsOf(-70.0)

        /** 11 dB. Single frames of steady noise come up to 9 dB above its quietest tenth. */
        val SPEECH_OVER_NOISE = WakeVadGate.gainOf(11.0)

        /** The Echo Show 5's microphone itself comes up to about -66 dBFS in a quiet room. */
        val MIN_THRESHOLD_RMS = WakeVadGate.rmsOf(-64.0)

        /** Speech at arm's length is about -40 dBFS. It must get through however loud the room is. */
        val MAX_THRESHOLD_RMS = WakeVadGate.rmsOf(-46.0)
    }
}
