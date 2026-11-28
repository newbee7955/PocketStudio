package cn.suishen.workshop

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A video analysis, a retrieval encoder and the language model share the device's memory budget.
 */
object HeavyInference {
    private val slot = Mutex()

    suspend fun <T> run(block: suspend () -> T): T = slot.withLock { block() }
}
