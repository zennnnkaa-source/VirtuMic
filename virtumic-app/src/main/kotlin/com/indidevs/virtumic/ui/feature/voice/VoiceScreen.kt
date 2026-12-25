package com.indidevs.virtumic.ui.feature.voice

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.indidevs.virtumic.voice.EffectSetting
import com.indidevs.virtumic.voice.VoiceChangerService
import com.indidevs.virtumic.voice.VoiceEffect
import com.indidevs.virtumic.voice.VoiceSettings
import com.indidevs.virtumic.voice.VoiceSettingsStore

@Composable
fun VoiceScreen() {
    val context = LocalContext.current
    val store = remember { VoiceSettingsStore(context) }
    var settings by remember { mutableStateOf(store.load()) }
    val voice by VoiceChangerService.state.collectAsStateWithLifecycle()

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) VoiceChangerService.start(context)
    }

    fun updateEffect(effect: VoiceEffect, change: (EffectSetting) -> EffectSetting) {
        val current: VoiceSettings = settings
        val next = current.toMutableMap()
        next[effect] = change(current.getValue(effect))
        settings = next
        VoiceChangerService.applySettings(context, next)
    }

    val enabledCount = settings.values.count { it.enabled }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Voice changer", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Changes only your own microphone. Off by default. " +
                            "Your raw voice is never sent: if no effect is on, the output is silence.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "In the target app, pick VirtuMic as the microphone. Otherwise others hear your real mic, not this output.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FilledTonalButton(
                            onClick = {
                                if (voice.running) {
                                    VoiceChangerService.stop(context)
                                } else {
                                    val granted = context.checkSelfPermission(
                                        Manifest.permission.RECORD_AUDIO
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (granted) {
                                        VoiceChangerService.start(context)
                                    } else {
                                        micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                }
                            }
                        ) {
                            Text(if (voice.running) "Stop" else "Start")
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = when {
                                voice.error != null -> voice.error!!
                                voice.running -> "Running · $enabledCount effect(s) on"
                                else -> "Off"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (voice.error != null) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                    if (enabledCount == 0) {
                        Text(
                            "No effect is on yet, so your voice will be silent while the changer runs.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        items(VoiceEffect.values().toList(), key = { it.name }) { effect ->
            val setting = settings.getValue(effect)
            EffectCard(
                effect = effect,
                setting = setting,
                onEnabledChange = { on -> updateEffect(effect) { it.copy(enabled = on) } },
                onP1Change = { v -> updateEffect(effect) { it.copy(p1 = v) } },
                onP2Change = { v -> updateEffect(effect) { it.copy(p2 = v) } }
            )
        }
    }
}

@Composable
private fun EffectCard(
    effect: VoiceEffect,
    setting: EffectSetting,
    onEnabledChange: (Boolean) -> Unit,
    onP1Change: (Float) -> Unit,
    onP2Change: (Float) -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(effect.label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Switch(checked = setting.enabled, onCheckedChange = onEnabledChange)
            }
            KnobRow(label = effect.p1Label, value = setting.p1, enabled = setting.enabled, onChange = onP1Change)
            effect.p2Label?.let { label ->
                KnobRow(label = label, value = setting.p2, enabled = setting.enabled, onChange = onP2Change)
            }
        }
    }
}

@Composable
private fun KnobRow(label: String, value: Float, enabled: Boolean, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.width(84.dp)
        )
        Slider(
            value = value,
            onValueChange = onChange,
            enabled = enabled,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = "${(value * 100).toInt()}%",
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.width(44.dp)
        )
    }
}
