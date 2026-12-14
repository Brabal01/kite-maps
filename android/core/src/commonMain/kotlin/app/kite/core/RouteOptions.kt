package app.kite.core

/** Fastest (provider default) or genuinely shortest (where the engine supports a distance bias). */
enum class RoutePreference(val key: String) {
    FASTEST("fastest"),
    SHORTEST("shortest");

    companion object {
        fun of(value: String?): RoutePreference =
            entries.firstOrNull { it.key.equals(value?.trim(), ignoreCase = true) } ?: FASTEST
    }
}

/** One option that can actually be requested from a routing engine. */
enum class RouteOption(val key: String) {
    HIGHWAYS("highways"),
    TOLLS("tolls"),
    FERRIES("ferries"),
    UNPAVED("unpaved"),
    STAIRS("stairs"),
    SHORTEST("shortest"),
}

/** The engine that actually produced the selected route, from [Route.source]. */
enum class RouteEngine(val source: String) {
    VALHALLA("valhalla"),
    GOOGLE("google"),
    OSRM("osm"),
    APPLE("apple");

    companion object {
        fun ofSource(source: String?): RouteEngine? =
            entries.firstOrNull { it.source == source?.trim()?.lowercase() }
    }
}

/**
 * C5 route preferences. The legacy avoid booleans stay the serialized settings; the new options
 * are additive and only the mode-relevant ones are ever passed to a provider.
 */
data class RouteOptions(
    val avoidHighways: Boolean = false,
    val avoidTolls: Boolean = false,
    val avoidFerries: Boolean = false,
    val avoidUnpaved: Boolean = false,
    val avoidStairs: Boolean = false,
    val preference: RoutePreference = RoutePreference.FASTEST,
) {
    /** The options that mean anything for this travel mode. */
    fun active(mode: TravelMode): Set<RouteOption> = buildSet {
        if (preference == RoutePreference.SHORTEST) add(RouteOption.SHORTEST)
        when (mode) {
            TravelMode.DRIVE -> {
                if (avoidHighways) add(RouteOption.HIGHWAYS)
                if (avoidTolls) add(RouteOption.TOLLS)
                if (avoidFerries) add(RouteOption.FERRIES)
                if (avoidUnpaved) add(RouteOption.UNPAVED)
            }
            TravelMode.BIKE -> {
                if (avoidFerries) add(RouteOption.FERRIES)
                if (avoidUnpaved) add(RouteOption.UNPAVED)
            }
            TravelMode.WALK -> {
                if (avoidFerries) add(RouteOption.FERRIES)
                if (avoidStairs) add(RouteOption.STAIRS)
            }
        }
    }

    val any: Boolean get() = avoidHighways || avoidTolls || avoidFerries ||
        avoidUnpaved || avoidStairs || preference == RoutePreference.SHORTEST
}

/** What the actual route provider could enforce, plus what the user asked for but it could not. */
data class RouteOptionReport(
    val engine: RouteEngine,
    val active: Set<RouteOption>,
    val unsupported: Set<RouteOption>,
) {
    val clean: Boolean get() = unsupported.isEmpty()
}

/**
 * C5 capability matrix. A provider is only credited with an option when its documented request
 * format genuinely carries it; everything else is reported as unsupported instead of pretending.
 */
object RouteOptionSupport {
    fun support(
        engine: RouterChoice,
        mode: TravelMode,
        appleAvoidOptions: Boolean = false,
    ): Set<RouteOption> = when (engine) {
        RouterChoice.VALHALLA -> when (mode) {
            TravelMode.DRIVE -> setOf(
                RouteOption.HIGHWAYS, RouteOption.TOLLS, RouteOption.FERRIES,
                RouteOption.UNPAVED, RouteOption.SHORTEST,
            )
            TravelMode.BIKE -> setOf(RouteOption.FERRIES, RouteOption.UNPAVED, RouteOption.SHORTEST)
            TravelMode.WALK -> setOf(RouteOption.FERRIES, RouteOption.STAIRS, RouteOption.SHORTEST)
        }
        // MKDirections carries highway/toll preferences on iOS 16+ for driving only.
        RouterChoice.APPLE -> if (mode == TravelMode.DRIVE && appleAvoidOptions) {
            setOf(RouteOption.HIGHWAYS, RouteOption.TOLLS)
        } else emptySet()
        RouterChoice.OSRM -> emptySet()
        // AUTO prefers Valhalla's capable fallback for the menu; the actual route report
        // uses the engine that really answered.
        RouterChoice.AUTO -> support(RouterChoice.VALHALLA, mode, appleAvoidOptions)
    }

    fun unsupported(
        options: RouteOptions,
        engine: RouterChoice,
        mode: TravelMode,
        appleAvoidOptions: Boolean = false,
    ): Set<RouteOption> {
        val active = options.active(mode)
        if (active.isEmpty()) return emptySet()
        return active - support(engine, mode, appleAvoidOptions)
    }

    /** The matrix keyed by the engine that actually answered (Google has no RouterChoice). */
    fun support(
        engine: RouteEngine,
        mode: TravelMode,
        appleAvoidOptions: Boolean = false,
    ): Set<RouteOption> = when (engine) {
        RouteEngine.VALHALLA -> support(RouterChoice.VALHALLA, mode)
        // Google's preview request only carries avoid flags for driving.
        RouteEngine.GOOGLE -> if (mode == TravelMode.DRIVE) {
            setOf(RouteOption.HIGHWAYS, RouteOption.TOLLS, RouteOption.FERRIES)
        } else emptySet()
        RouteEngine.OSRM -> emptySet()
        RouteEngine.APPLE -> support(RouterChoice.APPLE, mode, appleAvoidOptions)
    }

    fun unsupported(
        options: RouteOptions,
        engine: RouteEngine,
        mode: TravelMode,
        appleAvoidOptions: Boolean = false,
    ): Set<RouteOption> = options.active(mode) - support(engine, mode, appleAvoidOptions)

    /** The report for the route that was actually returned, or null when the source is unknown. */
    fun report(
        options: RouteOptions,
        source: String?,
        mode: TravelMode,
        appleAvoidOptions: Boolean = false,
    ): RouteOptionReport? {
        val engine = RouteEngine.ofSource(source) ?: return null
        val active = options.active(mode)
        return RouteOptionReport(engine, active, active - support(engine, mode, appleAvoidOptions))
    }

    /** A stable key for tests/UI state. */
    fun key(options: RouteOptions, mode: TravelMode): String =
        options.active(mode).joinToString(",") { it.key } + ":" + options.preference.key

    /** The engine a router choice attempts first, for UI labels before a route exists. */
    fun engineFor(choice: RouterChoice): RouteEngine = when (choice) {
        RouterChoice.VALHALLA, RouterChoice.AUTO -> RouteEngine.VALHALLA
        RouterChoice.OSRM -> RouteEngine.OSRM
        RouterChoice.APPLE -> RouteEngine.APPLE
    }
}
