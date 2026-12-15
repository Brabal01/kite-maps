package app.kite.core

/**
 * B2 (KITE_NEON_MUSE_V2): the single pure owner of transit layer visibility.
 *
 * Replaces the coupled behaviors that used to leak through generic map chrome:
 * - the old eye doubled as the generic chrome restore and the transit strip gate;
 * - X could switch Live vehicles off as a side effect of closing the strip;
 * - only Lines/Vehicles transitions auto-opened the strip, so Stops toggles behaved
 *   differently from every other layer.
 *
 * Here the three facts are independent: which layers are enabled, which tab is being
 * edited, and whether the panel is open. Panning, zooming, rotating, recentering, feed
 * refresh, network errors, coverage loss, or a vehicle disappearing never change this
 * state — only explicit user actions (tab taps, Off, X, the eye, Layers-sheet toggles)
 * transition it. Generic map chrome keeps its own separate state entirely.
 */
enum class TransitMapLayer {
    LIVE_VEHICLES, LINES, STOPS;

    companion object {
        /** Deterministic preference when a fallback edit target must be chosen. */
        val ORDER: List<TransitMapLayer> = listOf(LIVE_VEHICLES, LINES, STOPS)

        fun firstEnabled(enabled: Set<TransitMapLayer>): TransitMapLayer =
            ORDER.firstOrNull { it in enabled } ?: LIVE_VEHICLES
    }
}

data class TransitLayerPanelState(
    val enabledLayers: Set<TransitMapLayer> = emptySet(),
    val editTarget: TransitMapLayer = TransitMapLayer.LIVE_VEHICLES,
    val panelOpen: Boolean = false,
) {
    /** The transit eye: shown exactly when layers run but the panel is hidden. */
    val eyeVisible: Boolean get() = enabledLayers.isNotEmpty() && !panelOpen

    fun isEnabled(layer: TransitMapLayer): Boolean = layer in enabledLayers
}

object TransitLayerPanelPolicy {

    /** Settings restoration: enabled set from persisted toggles; panel starts hidden (eye). */
    fun restore(
        lines: Boolean,
        stops: Boolean,
        vehicles: Boolean,
    ): TransitLayerPanelState {
        val enabled = buildSet {
            if (vehicles) add(TransitMapLayer.LIVE_VEHICLES)
            if (lines) add(TransitMapLayer.LINES)
            if (stops) add(TransitMapLayer.STOPS)
        }
        return TransitLayerPanelState(
            enabledLayers = enabled,
            editTarget = TransitMapLayer.firstEnabled(enabled),
            panelOpen = false,
        )
    }

    /** Enabling any layer (Layers sheet, tab tap) opens the panel focused on that layer. */
    fun enableLayer(state: TransitLayerPanelState, layer: TransitMapLayer): TransitLayerPanelState =
        state.copy(
            enabledLayers = state.enabledLayers + layer,
            editTarget = layer,
            panelOpen = true,
        )

    /**
     * Tab tap: an inactive tab enables that layer and selects it; an active tab only becomes
     * the edit target — no other layer is ever turned off by selecting a tab.
     */
    fun tapTab(state: TransitLayerPanelState, layer: TransitMapLayer): TransitLayerPanelState =
        if (layer in state.enabledLayers) {
            state.copy(editTarget = layer, panelOpen = true)
        } else {
            enableLayer(state, layer)
        }

    /**
     * Disabling a layer from outside the panel (Layers sheet): the panel stays open while
     * any layer remains; turning off the last layer hides panel (and therefore the eye).
     */
    fun disableLayer(state: TransitLayerPanelState, layer: TransitMapLayer): TransitLayerPanelState {
        val remaining = state.enabledLayers - layer
        return when {
            remaining.isEmpty() -> state.copy(
                enabledLayers = remaining,
                editTarget = layer,
                panelOpen = false,
            )
            state.editTarget == layer -> state.copy(
                enabledLayers = remaining,
                editTarget = TransitMapLayer.firstEnabled(remaining),
            )
            else -> state.copy(enabledLayers = remaining)
        }
    }

    /**
     * The panel's Off button: disables ONLY the current edit target. If another layer
     * remains, a remaining active tab becomes the target deterministically and the panel
     * stays open. Off on the last layer hides both panel and eye.
     */
    fun turnOffCurrentTarget(state: TransitLayerPanelState): TransitLayerPanelState =
        disableLayer(state, state.editTarget)

    /** X hides ONLY the panel — layers, feeds, selected vehicle, and filters untouched. */
    fun closePanel(state: TransitLayerPanelState): TransitLayerPanelState =
        state.copy(panelOpen = false)

    /** The transit eye (or an explicit reopen) restores the prior selection and filters. */
    fun openPanel(
        state: TransitLayerPanelState,
        focus: TransitMapLayer? = null,
    ): TransitLayerPanelState =
        if (state.enabledLayers.isEmpty()) state.copy(panelOpen = false)
        else state.copy(
            panelOpen = true,
            editTarget = focus ?: state.editTarget.takeIf { it in state.enabledLayers }
                ?: TransitMapLayer.firstEnabled(state.enabledLayers),
        )

    /**
     * A selected vehicle disappearing (feed gap, layer still on) is a data event, not a
     * visibility request: panel state is deliberately unchanged.
     */
    fun onSelectedVehicleGone(state: TransitLayerPanelState): TransitLayerPanelState = state
}

/**
 * B1 (KITE_NEON_MUSE_V2): when the rising place sheet must own the top chrome.
 *
 * Hiding happens before the sheet's top edge can intersect the search bar/chips, and
 * restoration waits until the sheet has clearly retreated — the dead band between
 * [SHOW_FRACTION] and [HIDE_FRACTION] keeps the previous decision, so mid-drag states
 * never flicker. Fractions are measured live sheet height over full sheet height.
 */
object PlaceSheetChromePolicy {
    const val HIDE_FRACTION = 0.85f
    const val SHOW_FRACTION = 0.65f

    /** Safety margin (dp) above the measured chrome bottom where hiding must already happen. */
    const val HIDE_MARGIN_DP = 24f

    /** Extra retreat (dp) past the hide line before chrome may come back (anti-flicker band). */
    const val SHOW_BAND_DP = 48f

    fun shouldHide(sheetFraction: Float, previouslyHidden: Boolean): Boolean = when {
        sheetFraction >= HIDE_FRACTION -> true
        sheetFraction <= SHOW_FRACTION -> false
        else -> previouslyHidden
    }

    /**
     * Measured-bounds variant: hide BEFORE the rising sheet's top edge can intersect the
     * bottom of the top chrome (search bar + chips + notices), restore only after the sheet
     * has retreated a full hysteresis band below that line. Falls back to the fraction rule
     * when no bounds have been measured yet (both values zero), and never hides without a
     * sheet present.
     */
    fun shouldHideMeasured(
        sheetTopDp: Float,
        topChromeBottomDp: Float,
        sheetFraction: Float,
        previouslyHidden: Boolean,
    ): Boolean {
        if (!sheetPresent(sheetFraction)) return false
        if (topChromeBottomDp <= 0f) return shouldHide(sheetFraction, previouslyHidden)
        val hideLine = topChromeBottomDp + HIDE_MARGIN_DP
        return when {
            sheetTopDp <= hideLine -> true
            sheetTopDp >= hideLine + SHOW_BAND_DP -> false
            else -> previouslyHidden
        }
    }

    /** True when the sheet is present at all (any non-minimum content showing). */
    fun sheetPresent(sheetFraction: Float): Boolean = sheetFraction > 0.02f
}
