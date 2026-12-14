package app.kite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.*
import app.kite.core.*

/** A full-screen first-launch page: scrolls with very big text, with Skip always reachable on top. */
@Composable
private fun IntroPage(
    button: String,
    onButton: () -> Unit,
    onBack: () -> Unit,
    skipLabel: String,
    onSkip: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    // Drawn straight over the app (not in a Dialog): a Dialog's window didn't reach the bottom of
    // the screen on a Pixel, which hid the button. Back steps back or skips cleanly.
    androidx.compose.ui.backhandler.BackHandler { onBack() }
    val dark = LocalDark.current
    Box(Modifier.fillMaxSize().background(Aurora.canvas(dark)).pointerInput(Unit) { }) {
        AuroraTopVeil(height = 192.dp)
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 6.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.heightIn(min = 44.dp).clip(CircleShape).tap(onSkip).padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(skipLabel, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                        color = Aurora.accent(dark), maxLines = 1)
                }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = KSpace.sm),
                verticalArrangement = Arrangement.spacedBy(20.dp)) { content() }
            AuroraPrimaryButton(title = button, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth(),
                height = 54.dp, onClick = onButton)
        }
    }
}

@Composable
private fun IntroOption(title: String, detail: String, icon: ImageVector, picked: Boolean, tap: () -> Unit) {
    val dark = LocalDark.current
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).auroraCard(RoundedCornerShape(20.dp), selected = picked)
        .tap(tap).padding(16.dp), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Icon(icon, null, tint = if (picked) Vela.accent(dark) else secondaryText, modifier = Modifier.size(26.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontSize = KType.headline, fontWeight = FontWeight.SemiBold, color = primaryText)
            Text(detail, fontSize = KType.subheadline, color = secondaryText)
        }
        Icon(if (picked) Icons.Filled.CheckCircle else Icons.Outlined.Circle, null,
            tint = if (picked) Vela.accent(dark) else secondaryText, modifier = Modifier.size(24.dp))
    }
}

/** H6: concise two-step onboarding — data source, then contextual permissions, skippable throughout. */
@Composable
fun WelcomeScreen() {
    val s = AppSettings
    val czech = SettingsText.language == AppLanguage.CS
    var step by remember { mutableStateOf(OnboardingPolicy.STEP_SOURCE) }
    var openOnly by remember { mutableStateOf(false) }
    var notificationResult by remember { mutableStateOf<Boolean?>(null) }

    fun finish(skipped: Boolean) {
        // Keep the Step-1 data-source choice even when Step 2 is skipped.
        s.noGoogle = openOnly
        if (openOnly || skipped) s.wazeAsked = true
        s.welcomed = true
    }
    fun skip() = finish(skipped = true)

    when (step) {
        OnboardingPolicy.STEP_SOURCE -> IntroPage(
            button = SettingsText.pick("Pokračovat", "Next", SettingsText.language),
            onButton = { OnboardingPolicy.nextStep(step)?.let { step = it } },
            onBack = { skip() },
            skipLabel = SettingsText.pick("Přeskočit", "Skip", SettingsText.language),
            onSkip = { skip() },
        ) {
            KiteBrandHeader()
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(OnboardingPolicy.stepTitle(OnboardingPolicy.STEP_SOURCE, czech),
                    fontSize = 30.sp, lineHeight = 35.sp, fontWeight = FontWeight.Bold, color = primaryText)
                Text(OnboardingPolicy.stepSubtitle(OnboardingPolicy.STEP_SOURCE, czech),
                    fontSize = 17.sp, color = secondaryText)
            }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                IntroOption(
                    SettingsText.pick("Nejlepší výsledky", "Best results", SettingsText.language),
                    SettingsText.pick(
                        "Hledání, detaily míst, živý provoz a trasy od Googlu, anonymně. Samotná mapa jsou otevřená data.",
                        "Search, place details, live traffic and routes from Google, asked anonymously. The map itself is open data.",
                        SettingsText.language,
                    ),
                    Icons.Filled.AutoAwesome, !openOnly,
                ) { openOnly = false }
                IntroOption(
                    SettingsText.pick("Pouze otevřená data", "Open data only", SettingsText.language),
                    SettingsText.pick(
                        "Nic se neposílá Googlu. Hledání z OpenStreetMap a trasy z otevřených serverů.",
                        "Nothing is sent to Google. Search from OpenStreetMap and routes from open servers.",
                        SettingsText.language,
                    ),
                    Icons.Filled.Security, openOnly,
                ) { openOnly = true }
            }
            Text(SettingsText.pick("1. krok ze 2 · Další krok nabídne oprávnění.", "Step 1 of 2 · Next asks for permissions.",
                SettingsText.language), fontSize = KType.footnote, color = secondaryText)
        }
        else -> {
            val locationGranted = LocationService.authorized
            val notificationsGranted = notificationResult ?: false
            IntroPage(
                button = if (locationGranted || notificationsGranted) {
                    SettingsText.pick("Pokračovat", "Continue", SettingsText.language)
                } else {
                    SettingsText.pick("Pokračovat bez oprávnění", "Continue without", SettingsText.language)
                },
                onButton = { finish(skipped = false) },
                onBack = { OnboardingPolicy.backStep(step)?.let { step = it } ?: skip() },
                skipLabel = SettingsText.pick("Přeskočit", "Skip", SettingsText.language),
                onSkip = { skip() },
            ) {
                KiteBrandHeader()
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(OnboardingPolicy.stepTitle(OnboardingPolicy.STEP_PERMISSIONS, czech),
                        fontSize = 30.sp, lineHeight = 35.sp, fontWeight = FontWeight.Bold, color = primaryText)
                    Text(OnboardingPolicy.stepSubtitle(OnboardingPolicy.STEP_PERMISSIONS, czech),
                        fontSize = 17.sp, color = secondaryText)
                }
                PermissionCard(
                    title = SettingsText.pick("Poloha", "Location", SettingsText.language),
                    icon = Icons.Filled.MyLocation,
                    granted = locationGranted,
                    status = OnboardingPolicy.permissionFallbackText(OnboardingPermission.LOCATION, locationGranted, czech),
                    actionLabel = if (locationGranted) null else SettingsText.pick("Povolit polohu", "Allow location", SettingsText.language),
                    onAction = {
                        LocationService.ask()
                        LocationService.refreshPermission()
                    },
                )
                PermissionCard(
                    title = SettingsText.pick("Upozornění", "Notifications", SettingsText.language),
                    icon = Icons.Filled.Notifications,
                    granted = notificationsGranted,
                    status = OnboardingPolicy.permissionFallbackText(OnboardingPermission.NOTIFICATIONS, notificationsGranted, czech),
                    actionLabel = if (notificationsGranted) null else SettingsText.pick("Povolit upozornění", "Allow notifications", SettingsText.language),
                    onAction = {
                        NotificationPermission.request { notificationResult = it }
                    },
                )
                Text(SettingsText.pick("2. krok ze 2 · Obě oprávnění jsou volitelná.", "Step 2 of 2 · Both permissions are optional.",
                    SettingsText.language), fontSize = KType.footnote, color = secondaryText)
            }
        }
    }
}

@Composable
private fun PermissionCard(
    title: String,
    icon: ImageVector,
    granted: Boolean,
    status: String,
    actionLabel: String?,
    onAction: () -> Unit,
) {
    val dark = LocalDark.current
    Column(
        Modifier.fillMaxWidth().auroraCard(RoundedCornerShape(20.dp), selected = granted).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, null, tint = if (granted) Vela.accent(dark) else secondaryText, modifier = Modifier.size(24.dp))
            Text(title, fontSize = KType.headline, fontWeight = FontWeight.Bold, color = primaryText,
                modifier = Modifier.weight(1f))
            Text(
                if (granted) SettingsText.pick("Povoleno", "Allowed", SettingsText.language)
                else SettingsText.pick("Nepovoleno", "Not allowed", SettingsText.language),
                fontSize = KType.caption, fontWeight = FontWeight.SemiBold,
                color = if (granted) Vela.open else secondaryText,
            )
        }
        Text(status, fontSize = KType.subheadline, color = secondaryText)
        if (actionLabel != null) {
            Box(
                Modifier.heightIn(min = 44.dp).clip(CircleShape).background(Vela.chip(dark)).tap(onAction)
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(actionLabel, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 1)
            }
        }
    }
}

/**
 * Asked once after onboarding: whether to turn on live Waze reports. Localized and skippable.
 */
@Composable
fun WazeIntroScreen() {
    val s = AppSettings
    var on by remember { mutableStateOf(true) }
    val police = WazeAlert.Kind.POLICE in Waze.shares
    val lang = SettingsText.language
    fun commit(value: Boolean) { s.waze = value; s.wazeAsked = true }
    IntroPage(
        button = SettingsText.pick("Pokračovat", "Continue", lang),
        onButton = { commit(on) },
        onBack = { commit(false) },
        skipLabel = SettingsText.pick("Přeskočit", "Skip", lang),
        onSkip = { commit(false) },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // Only kinds Waze still shares, so the picture matches what Kite can really show.
            (if (police) listOf(WazeAlert.Kind.POLICE, WazeAlert.Kind.ACCIDENT, WazeAlert.Kind.HAZARD) else listOf(WazeAlert.Kind.CLOSURE))
                .forEach { WazeBadge(it, 56.dp) }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(SettingsText.pick("Dopravní hlášení", "Road alerts", lang), fontSize = 34.sp, fontWeight = FontWeight.Bold, color = primaryText)
                Text("BETA", fontSize = KType.caption, fontWeight = FontWeight.ExtraBold, color = Color.White,
                    modifier = Modifier.clip(CircleShape).background(Color(0xFFF29900)).padding(horizontal = 8.dp, vertical = 3.dp))
            }
            Text(
                if (police) SettingsText.pick(
                    "Živá hlášení policie, nehod a nebezpečí od řidičů Waze na mapě a jako výstrahy během jízdy, plus policejní heat mapa a skóre rizika.",
                    "Live police, crash and hazard reports from Waze drivers, on the map and as warnings while you drive, plus a police heat map and risk score.",
                    lang,
                ) else SettingsText.pick(
                    "Živé uzávěrky silnic z Waze na mapě a jako výstrahy během jízdy.",
                    "Live road closures from Waze, on the map and as warnings while you drive.",
                    lang,
                ),
                fontSize = 20.sp, color = secondaryText,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            IntroOption(
                SettingsText.pick("Zapnout dopravní hlášení", "Turn on road alerts", lang),
                SettingsText.pick(
                    "Kite se anonymně ptá Waze na oblast, kterou sledujete, a na vaši trasu. Hlášení zůstávají jen v tomto telefonu.",
                    "Kite asks Waze anonymously about the area you're looking at and your route. Reports Kite sees are kept only on this phone.",
                    lang,
                ),
                Icons.Outlined.NotificationsActive, on,
            ) { on = true }
            IntroOption(
                SettingsText.pick("Teď ne", "Not now", lang),
                SettingsText.pick("Nic se Waze neposílá.", "Nothing is sent to Waze.", lang),
                Icons.Outlined.NotificationsOff, !on,
            ) { on = false }
        }
        Text(SettingsText.pick(
            "Toto je beta: Waze oficiálně neumožňuje jiným aplikacím číst živou mapu, takže může kdykoli přestat fungovat. Změníte to v Nastavení › Dopravní hlášení.",
            "This is a beta: Waze doesn't officially allow other apps to read its live map, so it may stop working. You can change this any time in Settings › Road alerts.",
            lang,
        ), fontSize = KType.footnote, color = secondaryText)
    }
}
