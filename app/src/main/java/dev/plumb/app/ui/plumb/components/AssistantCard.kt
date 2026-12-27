package dev.plumb.app.ui.plumb.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.TextField
import dev.plumb.app.platform.voice.VoiceStatus
import dev.plumb.app.ui.plumb.AssistantState
import dev.plumb.app.ui.plumb.PlumbEvent

/**
 * The assistant's corner of the control panel: its last reply, tappable suggestions, a text box and
 * the talk button. Suggestions, typing and speech all send the same [PlumbEvent.Say].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssistantCard(
    assistant: AssistantState,
    voice: VoiceStatus,
    voiceNotice: String?,
    onEvent: (PlumbEvent) -> Unit,
    onTalk: () -> Unit,
) {
    val colors = PicoTheme.colorScheme
    val type = PicoTheme.typography
    var typed by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            if (assistant.smart) "Assistant · understands free speech (Claude)" else "Assistant",
            style = type.labelMedium, color = colors.labelTertiary,
        )
        Text(
            assistant.lastReply ?: "Say \"find pipes and cables\" and I'll guide you round the room.",
            style = type.bodyMediumMultiline, color = colors.labelPrimary,
            modifier = Modifier.semantics { contentDescription = "Assistant reply" },
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            assistant.suggestions.forEach { s ->
                Button(onClick = { onEvent(PlumbEvent.Say(s)) }, size = ButtonDefaults.Small) { Text(s) }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextField(
                typed, { typed = it }, modifier = Modifier.weight(1f).semantics { contentDescription = "Tell the assistant" },
                placeholder = { Text("Type a command…") },
            )
            Button(
                onClick = { if (typed.isNotBlank()) { onEvent(PlumbEvent.Say(typed)); typed = "" } },
                enabled = typed.isNotBlank(), size = ButtonDefaults.Small,
            ) { Text("Send") }
            Button(onClick = onTalk, enabled = voice == VoiceStatus.READY || voice == VoiceStatus.LISTENING, size = ButtonDefaults.Small) {
                Text(if (voice == VoiceStatus.UNAVAILABLE) "No voice" else voice.label)
            }
        }
        when {
            voice == VoiceStatus.UNAVAILABLE ->
                Text("This device has no speech service. Use the buttons or type.", style = type.bodySmall, color = colors.labelSecondary)
            voiceNotice != null -> Text(voiceNotice, style = type.bodySmall, color = colors.labelSecondary)
        }
    }
}
