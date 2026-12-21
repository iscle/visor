package com.macedonga.visor.data.internet

import com.macedonga.visor.domain.model.log.GlassesRequest
import com.macedonga.visor.domain.repository.log.RequestLogRepository
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** The requests the glasses made through the phone, newest last, in memory only: their links can carry tokens. */
@Singleton
class DefaultRequestLogRepository @Inject constructor() : RequestLogRepository {
    private val ids = AtomicLong()
    private val _items = MutableStateFlow<List<GlassesRequest>>(emptyList())
    override val items: StateFlow<List<GlassesRequest>> = _items.asStateFlow()

    fun start(url: String, source: Int, options: String = ""): Long {
        val id = ids.incrementAndGet()
        _items.update {
            (it + GlassesRequest(
                id,
                System.currentTimeMillis(),
                url,
                source,
                options
            )).takeLast(MAX)
        }
        return id
    }

    fun finish(id: Long, outcome: String, failed: Boolean, bytes: Long = 0) {
        _items.update { list ->
            val done = list.map {
                if (it.id == id) it.copy(
                    outcome = outcome,
                    failed = failed,
                    bytes = bytes,
                    millis = System.currentTimeMillis() - it.at
                ) else it
            }
            // A repeat that ended the same way is counted on the earlier entry, which moves to the repeat's place.
            val index = done.indexOfFirst { it.id == id }
            if (index <= 0) return@update done
            val now = done[index]
            val earlier = done.subList(0, index).lastOrNull { it.url == now.url }
                ?.takeIf { it.outcome == outcome && it.failed == failed } ?: return@update done
            done.mapNotNull {
                when (it.id) {
                    earlier.id -> null
                    id -> earlier.copy(times = earlier.times + 1, at = now.at)
                    else -> it
                }
            }
        }
    }

    /** A better name for what an entry reached, such as the server a TLS connection asked for. */
    fun rename(id: Long, url: String) {
        _items.update { list -> list.map { if (it.id == id) it.copy(url = url) else it } }
    }

    override fun clear() {
        _items.value = emptyList()
    }

    private companion object {
        const val MAX = 500
    }
}
