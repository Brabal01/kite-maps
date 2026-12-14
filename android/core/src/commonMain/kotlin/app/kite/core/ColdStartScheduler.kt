package app.kite.core

/** I4: named non-essential startup work that runs once, after the first usable frame. */
class DeferredWorkQueue {
    private val lock = KLock()
    private val tasks = LinkedHashMap<String, () -> Unit>()
    private var scheduled = 0
    private var executed = 0

    fun schedule(name: String, task: () -> Unit): Boolean = lock.locked {
        if (name in tasks) return false
        tasks[name] = task
        scheduled++
        true
    }

    fun size(): Int = lock.locked { tasks.size }
    fun scheduledCount(): Int = lock.locked { scheduled }
    fun executedCount(): Int = lock.locked { executed }

    /** Runs every queued task exactly once; exceptions in one task never block the others. */
    fun runAll(): Int {
        val pending = lock.locked {
            val copy = tasks.toList()
            tasks.clear()
            copy
        }
        var ran = 0
        for ((_, task) in pending) {
            runCatching { task() }
            ran++
        }
        lock.locked { executed += ran }
        return ran
    }

    fun clear() = lock.locked { tasks.clear() }
}

data class ColdStartSnapshot(
    val launchAtMillis: Long,
    val firstUsableAtMillis: Long?,
    val timeToFirstUsableMs: Long?,
    val deferredTasksScheduled: Int,
    val deferredTasksPending: Int,
    val deferredTasksExecuted: Int,
) {
    fun summary(czech: Boolean = false): String = if (czech) {
        "Studený start: první použitelná mapa/hledání ${timeToFirstUsableMs?.let { "$it ms" } ?: "neměřeno"}; " +
            "odložené úlohy $deferredTasksExecuted/$deferredTasksScheduled, čeká $deferredTasksPending"
    } else {
        "Cold start: first usable map/search ${timeToFirstUsableMs?.let { "$it ms" } ?: "not measured"}; " +
            "deferred tasks $deferredTasksExecuted/$deferredTasksScheduled, pending $deferredTasksPending"
    }
}

/**
 * I4: records launch -> first usable frame and owns the deferred queue. Nothing in the queue may run
 * from AppModel.init; KiteScreen releases it after the first usable composition.
 */
class ColdStartScheduler(private val now: () -> Long = { nowMillis() }) {
    val launchAtMillis: Long = now()
    val deferred = DeferredWorkQueue()
    private val lock = KLock()
    private var firstUsableAtMillis: Long? = null

    fun defer(name: String, task: () -> Unit): Boolean = deferred.schedule(name, task)

    fun markFirstUsableFrame(nowMs: Long = now()): Long = lock.locked {
        if (firstUsableAtMillis == null) firstUsableAtMillis = nowMs
        firstUsableAtMillis!!
    }

    fun runDeferred(): Int {
        if (firstUsableAtMillis == null) markFirstUsableFrame()
        return deferred.runAll()
    }

    fun snapshot(): ColdStartSnapshot = lock.locked {
        val first = firstUsableAtMillis
        ColdStartSnapshot(
            launchAtMillis = launchAtMillis,
            firstUsableAtMillis = first,
            timeToFirstUsableMs = first?.let { (it - launchAtMillis).coerceAtLeast(0L) },
            deferredTasksScheduled = deferred.scheduledCount(),
            deferredTasksPending = deferred.size(),
            deferredTasksExecuted = deferred.executedCount(),
        )
    }
}
