package com.indidevs.virtumic.ui.feature.floating

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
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
import com.indidevs.virtumic.floating.Bubble
import com.indidevs.virtumic.floating.FloatingBubblePrefs
import com.indidevs.virtumic.floating.FloatingMenuService

@Composable
fun FloatingScreen() {
    val context = LocalContext.current
    val overlayAllowed = Settings.canDrawOverlays(context)
    val states = remember {
        Bubble.entries.associateWith { mutableStateOf(FloatingBubblePrefs.isEnabled(context, it)) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Bubbles", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Turn off any bubble you don't need. Changes apply right away. Turning a bubble off also stops what it controls.",
            style = MaterialTheme.typography.bodyMedium
        )

        if (!overlayAllowed) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "ยังไม่ได้อนุญาต \"แสดงทับแอปอื่น\" bubble จะยังไม่ขึ้น",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Button(onClick = {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }) {
                        Text("เปิดการตั้งค่า")
                    }
                }
            }
        }

        BubbleRow(
            title = "Menu",
            subtitle = "เมนูเพลง ค้นหา เล่น/หยุด และ auto replay",
            checked = states.getValue(Bubble.MENU).value,
            onCheckedChange = {
                states.getValue(Bubble.MENU).value = it
                FloatingMenuService.setBubbleEnabled(context, Bubble.MENU, it)
            }
        )
        BubbleRow(
            title = "Record",
            subtitle = "ปุ่มอัดเสียงจากเกม (หยุดการอัดเมื่อปิด)",
            checked = states.getValue(Bubble.RECORD).value,
            onCheckedChange = {
                states.getValue(Bubble.RECORD).value = it
                FloatingMenuService.setBubbleEnabled(context, Bubble.RECORD, it)
            }
        )
        BubbleRow(
            title = "Voice",
            subtitle = "ปุ่มเปิด/ปิด voice changer (หยุดการทำงานเมื่อปิด)",
            checked = states.getValue(Bubble.VOICE).value,
            onCheckedChange = {
                states.getValue(Bubble.VOICE).value = it
                FloatingMenuService.setBubbleEnabled(context, Bubble.VOICE, it)
            }
        )
    }
}

@Composable
private fun BubbleRow(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }
}
