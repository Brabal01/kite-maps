package app.kite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.AppModel
import app.kite.AppTab
import app.kite.Fmt
import app.kite.LocalDark
import app.kite.PillButton
import app.kite.Vela
import app.kite.core.RouteExplanationSnapshot
import app.kite.core.SymbolicPlace
import app.kite.core.TripAssistantChipKind
import app.kite.glass
import app.kite.primaryText
import app.kite.secondaryText

/**
 * V2 A2: compact natural-language entry + editable proposal chips + route explanation.
 * No full-screen chat anywhere: proposals render inline where the user already is, provenance
 * is always visible, and nothing applies until the user taps Apply.
 */

private fun chipDisplayLabel(kind: TripAssistantChipKind, label: String): String {
    val schedulePrefix = when (kind) {
        TripAssistantChipKind.SCHEDULE -> when {
            label.startsWith("arrive_by:") -> "arrive_by:"
            label.startsWith("depart_at:") -> "depart_at:"
            else -> null
        }
        else -> null
    } ?: return label
    val millis = label.removePrefix(schedulePrefix).toLongOrNull() ?: return label
    val word = if (schedulePrefix.startsWith("arrive")) "Arrive by" else "Depart at"
    return "$word ${Fmt.time(millis)}"
}

@Composable
fun KiteAiAskRow(model: AppModel, placeholder: String, onAsk: (String) -> Unit) {
    val dark = LocalDark.current
    var text by remember { mutableStateOf("") }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
            .glass(RoundedCornerShape(20.dp)).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.Filled.AutoAwesome, null, tint = Vela.accentText(dark), modifier = Modifier.size(20.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (text.isEmpty()) {
                Text(
                    placeholder, fontSize = 15.sp, color = secondaryText, maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                textStyle = TextStyle(fontSize = 15.sp, color = primaryText),
                cursorBrush = SolidColor(Vela.accentText(dark)),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (model.kiteAi.busy) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        } else {
            PillButton(
                SettingsText.pick("Zeptat se", "Ask"), Icons.Filled.AutoAwesome, filled = true,
            ) {
                val q = text.trim()
                if (q.isNotEmpty()) onAsk(q)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KiteAiProposalCard(model: AppModel) {
    val state = model.kiteAi
    val dark = LocalDark.current
    val proposal = state.proposal
    val notice = state.notice

    if (state.busy) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
                .glass(RoundedCornerShape(20.dp)).padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Text(
                SettingsText.pick("Přemýšlím na zařízení…", "Thinking on-device…"),
                fontSize = 14.sp, color = primaryText,
            )
        }
        return
    }
    if (proposal == null && notice == null) return

    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
            .glass(RoundedCornerShape(20.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Filled.AutoAwesome, null, tint = Vela.accentText(dark), modifier = Modifier.size(18.dp))
            Text(
                proposal?.provenanceLabel ?: SettingsText.pick("Kite AI", "Kite AI"),
                fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Vela.accentText(dark),
                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Box(
                Modifier.size(36.dp).clip(CircleShape).tap { model.cancelKiteAi() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Close, SettingsText.pick("Zrušit", "Cancel"), tint = secondaryText, modifier = Modifier.size(18.dp))
            }
        }

        if (proposal != null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                proposal.chips().forEach { chip ->
                    val editable = chip.kind in setOf(
                        TripAssistantChipKind.MODE, TripAssistantChipKind.AVOID,
                        TripAssistantChipKind.VIA, TripAssistantChipKind.SCHEDULE,
                    )
                    Box(
                        Modifier.clip(CircleShape)
                            .background(Vela.chip(dark))
                            .then(if (editable) Modifier.tap { model.editKiteAiChip(chip) } else Modifier)
                            .semantics {
                                if (editable) {
                                    contentDescription = chipDisplayLabel(chip.kind, chip.label) + ", " +
                                        SettingsText.pick("klepnutím upravit", "tap to edit")
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text(
                            chipDisplayLabel(chip.kind, chip.label),
                            fontSize = 13.sp, color = primaryText, maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            proposal.plan?.clarificationQuestion?.let { question ->
                Text(question, fontSize = 14.sp, color = secondaryText, maxLines = 3)
            }
            when {
                proposal.needsDisambiguation -> {
                    Text(
                        SettingsText.pick("Které místo myslíte?", "Which place did you mean?"),
                        fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = primaryText,
                    )
                    proposal.destinationChoices.forEach { place ->
                        Text(
                            listOfNotNull(place.name, place.address).joinToString(" · "),
                            fontSize = 14.sp, color = Vela.accentText(dark),
                            modifier = Modifier.tap { model.pickKiteAiDestination(place) }
                                .padding(vertical = 4.dp),
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                proposal.missingSymbol != null -> {
                    val symbol = proposal.missingSymbol
                    Text(
                        if (symbol == SymbolicPlace.WORK) SettingsText.pick(
                            "Nejdřív nastavte Práci v nastavení.",
                            "Set Work in Settings first.",
                        ) else SettingsText.pick(
                            "Nejdřív nastavte Domov v nastavení.",
                            "Set Home in Settings first.",
                        ),
                        fontSize = 14.sp, color = secondaryText, maxLines = 3,
                    )
                    PillButton(
                        SettingsText.pick("Otevřít nastavení", "Open Settings"),
                        Icons.Filled.AutoAwesome,
                    ) { model.tab = AppTab.SETTINGS }
                }
                else -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillButton(
                            SettingsText.pick("Použít plán", "Apply plan"),
                            Icons.Filled.AutoAwesome, filled = true,
                        ) { model.confirmKiteAiProposal() }
                        Text(
                            SettingsText.pick("Zatím se nic nezměnilo.", "Nothing has changed yet."),
                            fontSize = 12.sp, color = secondaryText,
                            modifier = Modifier.align(Alignment.CenterVertically),
                        )
                    }
                }
            }
        }
        if (notice != null) {
            Text(notice, fontSize = 14.sp, color = secondaryText, maxLines = 4)
        }
    }
}

/** Route explanation pinned to the revision it was computed from; stale snapshots never render. */
@Composable
fun KiteAiExplainCard(explanation: RouteExplanationSnapshot?, currentRevision: Long) {
    val snapshot = explanation?.takeIf { it.revision == currentRevision } ?: return
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
            .glass(RoundedCornerShape(20.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(snapshot.text, fontSize = 14.sp, color = primaryText, maxLines = 6)
        Text(
            snapshot.provenance,
            fontSize = 11.sp, fontWeight = FontWeight.Bold,
            color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}
