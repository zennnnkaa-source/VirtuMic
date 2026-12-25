package com.indidevs.virtumic.floating

import android.content.Intent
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
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.indidevs.virtumic.record.RecordConsentActivity
import com.indidevs.virtumic.record.RecordingService
import com.indidevs.virtumic.ui.theme.MyApplicationTheme
import kotlinx.coroutines.delay

/**
 * Separate floating bubble: tap to start recording (asks for consent), tap again to stop.
 * Shows an elapsed mm:ss timer while recording.
 */
@Composable
fun FloatingRecordButton(onDrag: (dx: Float, dy: Float) -> Unit) {
    val context = LocalContext.current
    val state by RecordingService.state.collectAsState()
    var nowMillis by remember { mutableStateOf(System.currentTimeMillis()) }

    LaunchedEffect(state.isRecording, state.startedAtMillis) {
        while (state.isRecording) {
            nowMillis = System.currentTimeMillis()
            delay(250)
        }
    }

    val elapsedSeconds = if (state.isRecording) {
        ((nowMillis - state.startedAtMillis) / 1000).coerceAtLeast(0L)
    } else {
        0L
    }

    MyApplicationTheme {
        Row(
            modifier = Modifier
                .height(48.dp)
                .shadow(8.dp, CircleShape)
                .clip(CircleShape)
                .background(
                    if (state.isRecording) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    }
                )
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        onDrag(dragAmount.x, dragAmount.y)
                    }
                }
                .clickable {
                    if (state.isRecording) {
                        RecordingService.requestStop(context)
                    } else {
                        context.startActivity(
                            Intent(context, RecordConsentActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (state.isRecording) Icons.Default.Stop else Icons.Default.Mic,
                contentDescription = if (state.isRecording) "Stop recording" else "Start recording",
                tint = if (state.isRecording) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onSecondaryContainer
                }
            )
            if (state.isRecording) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = formatElapsed(elapsedSeconds),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }
    }
}

private fun formatElapsed(totalSeconds: Long): String =
    "%02d:%02d".format(totalSeconds / 60, totalSeconds % 60)
