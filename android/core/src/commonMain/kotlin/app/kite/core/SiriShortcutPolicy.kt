package app.kite.core

/** G15 deterministic Siri/Shortcuts command set (mirrors the AppIntents). */
enum class SiriCommand(val key: String) {
    HOME("home"),
    WORK("work"),
    CAR("car"),
    FAVORITES("favorites"),
    DEPARTURES("departures");

    companion object {
        fun of(key: String?): SiriCommand? =
            entries.firstOrNull { it.key == key?.trim()?.lowercase() || it.name.equals(key?.trim(), ignoreCase = true) }
    }
}

/**
 * G15 cold-start queue: a shortcut fired before the app/map/location is ready is held
 * (latest command wins) and executed exactly once when ready — never dropped, never
 * duplicated. The host calls [markReady] once initialization completes.
 */
class SiriLaunchQueue {
    private var pending: SiriCommand? = null
    private var ready = false

    val isReady: Boolean get() = ready
    val pendingCommand: SiriCommand? get() = pending

    /** Returns the command to execute NOW, or null when it was queued for later. */
    fun enqueue(command: SiriCommand): SiriCommand? {
        if (ready) return command
        pending = command
        return null
    }

    /** Marks ready and flushes the held command (once). */
    fun markReady(): SiriCommand? {
        ready = true
        val flushed = pending
        pending = null
        return flushed
    }
}

object SiriShortcutPolicy {

    /** Resolve by the shared LaunchKind name ("HOME"/"WORK"/"CAR") or command key. */
    fun fromKindName(name: String?): SiriCommand? = SiriCommand.of(name)

    /**
     * Missing-address handling: idle → null (the caller opens the place picker);
     * mid-drive → a localized voice alert that never interrupts guidance.
     * FAVORITES/DEPARTURES need no saved address and always resolve to null here.
     */
    fun missingMessage(command: SiriCommand, czech: Boolean, midDrive: Boolean): String? = when (command) {
        SiriCommand.FAVORITES, SiriCommand.DEPARTURES -> null
        SiriCommand.HOME -> when {
            !midDrive -> null
            czech -> "Nemáte uložený domov. Nastavte si ho v Uložených po této jízdě."
            else -> "No home saved yet. Set it in Saved after this drive."
        }
        SiriCommand.WORK -> when {
            !midDrive -> null
            czech -> "Nemáte uloženou práci. Nastavte si ji v Uložených po této jízdě."
            else -> "No work saved yet. Set it in Saved after this drive."
        }
        SiriCommand.CAR -> if (czech) {
            "Žádné uložené místo auta. Klepněte na P na mapě, když zaparkujete."
        } else {
            "No parking spot saved yet. Tap P on the map when you park."
        }
    }

    fun missingNotice(command: SiriCommand, czech: Boolean): String? = when (command) {
        SiriCommand.HOME -> if (czech) "Nemáte uložený domov." else "No home saved yet."
        SiriCommand.WORK -> if (czech) "Nemáte uloženou práci." else "No work saved yet."
        SiriCommand.CAR -> missingMessage(command, czech, midDrive = false)
        SiriCommand.FAVORITES, SiriCommand.DEPARTURES -> null
    }
}
