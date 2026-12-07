package app.kite

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Android always renders with MapLibre; Apple Maps is iOS-only. */
@Composable
actual fun AppleMapView(model: AppModel, modifier: Modifier) {}
