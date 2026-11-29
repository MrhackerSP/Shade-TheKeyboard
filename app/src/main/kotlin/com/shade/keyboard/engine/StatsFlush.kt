package com.shade.keyboard.engine

/**
 * Shared periodic flusher for the in-memory learning counters (acceptance-rate
 * adapter, confidence calibrator, sentence-position scorer, source weights).
 *
 * These counters sit on the suggestion hot path: they used to write a
 * SharedPreferences entry on EVERY candidate-list change (several disk writes
 * per keystroke). Now the counters only touch memory per event and are pushed
 * to disk on a 30-second daemon timer, plus an explicit [flushAll] from
 * ShadeService.onDestroy so nothing is lost when the process dies.
 */
object StatsFlush {

    private val lock = Any()
    private val tasks = LinkedHashSet<() -> Unit>()
    private var timer: java.util.Timer? = null

    /** Registers a flush task and lazily starts the daemon timer (30s cadence). */
    fun register(task: () -> Unit) {
        synchronized(lock) {
            tasks.add(task)
            if (timer == null) {
                timer = java.util.Timer("shade-stats-flush", true).apply {
                    schedule(object : java.util.TimerTask() {
                        override fun run() = flushAll()
                    }, FLUSH_PERIOD_MS, FLUSH_PERIOD_MS)
                }
            }
        }
    }

    fun flushAll() {
        val snapshot = synchronized(lock) { tasks.toList() }
        for (task in snapshot) runCatching { task() }
    }

    private const val FLUSH_PERIOD_MS = 30_000L
}
