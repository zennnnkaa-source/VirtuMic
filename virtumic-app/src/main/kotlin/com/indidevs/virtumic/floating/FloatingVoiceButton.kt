package com.indidevs.virtumic.floating

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.indidevs.virtumic.ui.theme.MyApplicationTheme
import com.indidevs.virtumic.voice.VoiceChangerService
import com.indidevs.virtumic.voice.VoicePermissionActivity

/** Separate floating bubble that turns the voice changer on or off. */
@Composable
fun FloatingVoiceButton(onDrag: (dx: Float, dy: Float) -> Unit) {
    val context = LocalContext.current
    val state by VoiceChangerService.state.collectAsState()

    MyApplicationTheme {
        Row(
            modifier = Modifier
                .height(48.dp)
                .shadow(8.dp, CircleShape)
                .clip(CircleShape)
                .background(
                    if (state.running) MaterialTheme.colorScheme.tertiary
                    else MaterialTheme.colorScheme.tertiaryContainer
                )
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        onDrag(dragAmount.x, dragAmount.y)
                    }
                }
                .clickable {
                    if (state.running) {
                        VoiceChangerService.stop(context)
                    } else {
                        val hasMic = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                            PackageManager.PERMISSION_GRANTED
                        if (hasMic) {
                            VoiceChangerService.start(context)
                        } else {
                            context.startActivity(
                                Intent(context, VoicePermissionActivity::class.java)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                }
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (state.running) Icons.Default.Stop else Icons.Default.RecordVoiceOver,
                contentDescription = if (state.running) "Turn voice changer off" else "Turn voice changer on",
                tint = if (state.running) MaterialTheme.colorScheme.onTertiary
                else MaterialTheme.colorScheme.onTertiaryContainer
            )
            if (state.running) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "VOICE",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onTertiary
                )
            }
        }
    }
}
