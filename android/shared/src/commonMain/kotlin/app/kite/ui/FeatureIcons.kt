package app.kite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AltRoute
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import app.kite.LocalDark
import app.kite.core.FeatureRole
import app.kite.core.SettingsLayout

/** One vector source of truth for Layers and Settings. */
fun featureIconVector(role: FeatureRole): ImageVector = when (role) {
    FeatureRole.SETTINGS -> Icons.Filled.Settings
    FeatureRole.FUEL_PRICES -> Icons.Filled.LocalGasStation
    FeatureRole.MAP_LAYERS -> Icons.Filled.Layers
    FeatureRole.BASEMAP -> Icons.Outlined.Map
    FeatureRole.SATELLITE -> Icons.Filled.Public
    FeatureRole.THREE_D -> Icons.Filled.ViewInAr
    FeatureRole.TERRAIN -> Icons.Filled.Terrain
    FeatureRole.NAVIGATION -> Icons.Filled.Navigation
    FeatureRole.ROUTE_PROVIDER -> Icons.AutoMirrored.Filled.AltRoute
    FeatureRole.TRANSIT, FeatureRole.TRANSIT_LINES -> Icons.Filled.Tram
    FeatureRole.TRANSIT_STOPS -> Icons.Filled.Place
    FeatureRole.TRANSIT_VEHICLES -> Icons.Filled.DirectionsBus
    FeatureRole.TRANSIT_PROVIDER -> Icons.Filled.Cloud
    FeatureRole.TRAFFIC -> Icons.Filled.Traffic
    FeatureRole.SPEED_CAMERAS -> Icons.Filled.PhotoCamera
    FeatureRole.PLATE_CAMERAS -> Icons.Filled.Pin
    FeatureRole.SURVEILLANCE_CAMERAS -> Icons.Filled.Videocam
    FeatureRole.LIVE_CAMERAS -> Icons.Filled.Camera
    FeatureRole.LIVE_ROAD_CAMERAS -> Icons.Filled.AddRoad
    FeatureRole.WEBCAMS -> Icons.Filled.Landscape
    FeatureRole.ROUTE_CAMERAS -> Icons.Filled.Directions
    FeatureRole.CAMERA_WARNING -> Icons.Filled.RecordVoiceOver
    FeatureRole.SPEED_LIMIT -> Icons.Filled.Speed
    FeatureRole.ROAD_ALERTS -> Icons.Filled.Warning
    FeatureRole.WAZE_POLICE -> Icons.Filled.LocalPolice
    FeatureRole.WAZE_ACCIDENT -> Icons.Filled.CarCrash
    FeatureRole.WAZE_HAZARD -> Icons.Filled.Warning
    FeatureRole.WAZE_WEATHER -> Icons.Filled.Cloud
    FeatureRole.WAZE_ROADWORKS -> Icons.Filled.Construction
    FeatureRole.WAZE_CLOSURE -> Icons.Filled.Block
    FeatureRole.WAZE_JAM -> Icons.Filled.Traffic
    FeatureRole.POLICE_HEATMAP -> Icons.Filled.LocalFireDepartment
    FeatureRole.POLICE_RISK -> Icons.Filled.Policy
    FeatureRole.POLICE_AIRCRAFT -> Icons.Filled.Flight
    FeatureRole.PLACES -> Icons.Filled.Place
    FeatureRole.HOME -> Icons.Filled.Home
    FeatureRole.WORK -> Icons.Filled.Work
    FeatureRole.PRIVACY, FeatureRole.OPEN_DATA -> Icons.Filled.Shield
    FeatureRole.KITE_AI -> Icons.Filled.AutoAwesome
    FeatureRole.ABOUT -> Icons.Filled.Info
    FeatureRole.DIAGNOSTICS -> Icons.Filled.BugReport
    FeatureRole.CREDITS -> Icons.Filled.Description
    FeatureRole.THEME -> Icons.Filled.Contrast
    FeatureRole.LANGUAGE -> Icons.Filled.Translate
    FeatureRole.UNITS -> Icons.Filled.Straighten
    FeatureRole.PARKING -> Icons.Filled.LocalParking
    FeatureRole.ZOOM -> Icons.Filled.ZoomIn
    FeatureRole.TOLLS -> Icons.Filled.Toll
    FeatureRole.MOTORWAY -> Icons.Filled.AddRoad
    FeatureRole.CLEAN_AIR -> Icons.Filled.Eco
    FeatureRole.AUTO_DRIVE -> Icons.Filled.DirectionsCar
    FeatureRole.VOICE -> Icons.AutoMirrored.Filled.VolumeUp
    FeatureRole.CONNECTION -> Icons.Filled.Sync
    FeatureRole.FERRY -> Icons.Filled.DirectionsBoat
    FeatureRole.UNPAVED -> Icons.Filled.Terrain
    FeatureRole.STAIRS -> Icons.Filled.Stairs
    FeatureRole.PREFERENCE -> Icons.Filled.Bolt
}

fun featureColor(role: FeatureRole): Color = Color(0xFF000000L or role.color)

/** The one Aurora icon container used by Settings, Layers and their status rows. */
@Composable
fun FeatureIconBox(
    role: FeatureRole,
    modifier: Modifier = Modifier,
    size: Int = SettingsLayout.ICON_CONTAINER_DP,
) {
    val dark = LocalDark.current
    val tint = featureColor(role)
    val ink = lerp(tint, if (dark) Color.White else Color.Black, if (dark) 0.38f else 0.24f)
    val shape = RoundedCornerShape((size * 0.3f).dp)
    Box(
        modifier.size(size.dp).clip(shape)
            .background(Brush.verticalGradient(listOf(
                tint.copy(alpha = if (dark) 0.34f else 0.18f),
                tint.copy(alpha = if (dark) 0.16f else 0.08f),
            )))
            .border(1.dp, tint.copy(alpha = if (dark) 0.42f else 0.22f), shape)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            featureIconVector(role), null, tint = ink,
            modifier = Modifier.size((size * 0.56f).dp),
        )
    }
}
