package com.macedonga.visor.data.live

import com.macedonga.visor.domain.model.media.Rung
import com.macedonga.visor.domain.model.media.StreamQuality
import com.macedonga.visor.domain.model.media.StreamStats
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where the stream stands on the quality ladder: the rung asked for, whether Visor picks it, and the decoder's generation. */
@Singleton
class LiveLadder @Inject constructor() {
    private val pilot = QualityPilot()

    /** What the stream is asked to be right now, and whether Visor picks it. */
    private val _rung = MutableStateFlow<Rung?>(null)
    val rung: StateFlow<Rung?> = _rung.asStateFlow()
    private val _auto = MutableStateFlow(true)
    val auto: StateFlow<Boolean> = _auto.asStateFlow()

    /** Bumped at every start and size change, so the decoder is rebuilt for the size asked for. */
    private val _generation = MutableStateFlow(0)
    val generation: StateFlow<Int> = _generation.asStateFlow()

    @Volatile
    var requested: StreamQuality = StreamQuality.LOW
        private set

    /** A new stream, beginning at [rung]. */
    fun begin(auto: Boolean, rung: Rung, now: Long) {
        _auto.value = auto
        pilot.reset(now)
        _rung.value = rung
    }

    /**
     * A quality picked while the stream runs: [rung] when the person chose one, the top of the ladder for auto. The
     * rung to configure now, or null when nothing changes. A new size is a new generation, as with the pilot's.
     */
    fun retune(auto: Boolean, rung: Rung, now: Long): Rung? {
        val before = _rung.value
        if (auto == _auto.value && (auto || rung == before)) return null
        _auto.value = auto
        pilot.reset(now)
        _rung.value = rung
        requested = rung.quality
        if (before?.quality != rung.quality) _generation.value += 1
        return rung
    }

    /** A run of the stream asks for the rung reached so far, or [fallback] before there is one. */
    fun ask(fallback: StreamQuality) {
        requested = _rung.value?.quality ?: fallback
    }

    fun newGeneration() {
        _generation.value += 1
    }

    /** The glasses refused the rung: the one below, or null at the bottom. */
    fun refused(now: Long): Rung? {
        val next = pilot.refused(now) ?: return null
        _rung.value = next
        requested = next.quality
        return next
    }

    /** One second of the pilot: the new rung to configure, or null to stay. A new size is a new generation. */
    fun step(now: Long, stats: StreamStats, thermal: String?, supported: Int?, holdSize: Boolean): Rung? {
        val next = pilot.step(now, stats, thermal, supported, holdSize) ?: return null
        val before = _rung.value
        _rung.value = next
        if (before?.quality != next.quality) {
            requested = next.quality
            _generation.value += 1
        }
        return next
    }
}
