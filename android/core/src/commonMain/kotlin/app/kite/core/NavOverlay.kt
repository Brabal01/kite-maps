package app.kite.core

/**
 * E2 (KITE_NEON_MUSE_V2): ONE presentation owner for overlays reachable during guidance.
 *
 * Exactly one kind wins at a time (priority order below), so secondary surfaces never stack
 * modals over each other or dim the whole map: lists (itinerary, all steps, along-route) are
 * compact bottom sheets, search surfaces are map-first top panels, and layers/settings stay
 * their existing bottom sheets. Back closes ONLY the current kind — it never ends guidance;
 * with no overlay up, the caller's existing end-confirmation flow applies.
 */
enum class NavOverlayKind {
    NONE, ITINERARY, ALTERNATIVES, CONFIRM_END, ALL_STEPS,
    ALONG_ROUTE, ADD_STOP, PLACE_PREVIEW, LAYERS, SETTINGS, SHARE,
}

object NavOverlayPresentation {

    fun resolve(
        itineraryOpen: Boolean = false,
        alternativesOpen: Boolean = false,
        confirmEnd: Boolean = false,
        showSteps: Boolean = false,
        showAlong: Boolean = false,
        addingStop: Boolean = false,
        placePreview: Boolean = false,
        showLayers: Boolean = false,
        showSettings: Boolean = false,
        showShare: Boolean = false,
    ): NavOverlayKind = when {
        itineraryOpen -> NavOverlayKind.ITINERARY
        alternativesOpen -> NavOverlayKind.ALTERNATIVES
        confirmEnd -> NavOverlayKind.CONFIRM_END
        showSteps -> NavOverlayKind.ALL_STEPS
        showAlong -> NavOverlayKind.ALONG_ROUTE
        addingStop -> NavOverlayKind.ADD_STOP
        placePreview -> NavOverlayKind.PLACE_PREVIEW
        showLayers -> NavOverlayKind.LAYERS
        showSettings -> NavOverlayKind.SETTINGS
        showShare -> NavOverlayKind.SHARE
        else -> NavOverlayKind.NONE
    }

    /** Back dismisses the current overlay level; it never ends guidance by itself. */
    fun backClosesOverlay(kind: NavOverlayKind): Boolean = kind != NavOverlayKind.NONE
}
