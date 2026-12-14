package app.kite.core

/** H6: two-step, skippable onboarding for genuinely new installs only. */
enum class OnboardingPermission(val key: String) {
    LOCATION("location"),
    NOTIFICATIONS("notifications"),
}

data class OnboardingPermissionState(
    val locationGranted: Boolean = false,
    val notificationsGranted: Boolean = false,
) {
    fun granted(permission: OnboardingPermission): Boolean = when (permission) {
        OnboardingPermission.LOCATION -> locationGranted
        OnboardingPermission.NOTIFICATIONS -> notificationsGranted
    }
}

object OnboardingPolicy {
    const val STEP_SOURCE = 0
    const val STEP_PERMISSIONS = 1
    const val STEP_COUNT = 2

    /**
     * Any saved place, Home, Work, trip history or recents proves this is a returning user whose
     * data predates onboarding; they must never be shown it or have anything reset.
     */
    fun hasReturningUserData(
        savedPlaces: Int,
        homeSet: Boolean,
        workSet: Boolean,
        tripHistory: Int,
        recents: Int,
        recentPlaces: Int = 0,
    ): Boolean = savedPlaces > 0 || homeSet || workSet || tripHistory > 0 || recents > 0 || recentPlaces > 0

    fun shouldShowOnboarding(welcomed: Boolean, hasReturningUserData: Boolean): Boolean =
        !welcomed && !hasReturningUserData

    /** Upgraded returning users are auto-marked welcomed so they are never trapped or reset. */
    fun shouldAutoMarkWelcomed(welcomed: Boolean, hasReturningUserData: Boolean): Boolean =
        !welcomed && hasReturningUserData

    fun nextStep(step: Int): Int? = if (step < STEP_COUNT - 1) step + 1 else null

    /** Back on step 1 returns to the data-source step; on step 0 it skips cleanly. */
    fun backStep(step: Int): Int? = if (step > 0) step - 1 else null

    fun canContinueWithoutPermissions(): Boolean = true

    fun stepTitle(step: Int, czech: Boolean): String = when (step) {
        STEP_SOURCE -> if (czech) "Zdroj mapových dat" else "Choose your map data"
        else -> if (czech) "Oprávnění" else "Permissions"
    }

    fun stepSubtitle(step: Int, czech: Boolean): String = when (step) {
        STEP_SOURCE -> if (czech) {
            "Vyberte zdroj hledání, míst a tras. Později to změníte v Nastavení."
        } else {
            "Pick a source for search, places and directions. You can change it later in Settings."
        }
        else -> if (czech) {
            "Poloha slouží k zobrazení vaší pozice a navigaci; upozornění pro parkovací časovač a výstrahy. Kite funguje i bez nich."
        } else {
            "Location centers the map and guides you; notifications power the parking timer and alerts. Kite stays fully usable without them."
        }
    }

    fun permissionFallbackText(permission: OnboardingPermission, granted: Boolean, czech: Boolean): String {
        val name = when (permission) {
            OnboardingPermission.LOCATION -> if (czech) "Poloha" else "Location"
            OnboardingPermission.NOTIFICATIONS -> if (czech) "Upozornění" else "Notifications"
        }
        if (granted) {
            return if (czech) "$name je povolená." else "$name is allowed."
        }
        return when (permission) {
            OnboardingPermission.LOCATION -> if (czech) {
                "Bez polohy můžete mapu posouvat a plánovat ručně; později ji povolíte v Nastavení."
            } else {
                "Without location you can still pan the map and plan manually; allow it later in Settings."
            }
            OnboardingPermission.NOTIFICATIONS -> if (czech) {
                "Bez upozornění poběží parkovací časovač jen v aplikaci; později je povolíte v Nastavení."
            } else {
                "Without notifications the parking timer runs in-app only; allow them later in Settings."
            }
        }
    }
}
