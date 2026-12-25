package com.indidevs.virtumic.voice

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * Invisible activity opened from the floating voice button when the microphone permission is missing.
 * Asks for it, starts the voice changer if granted, then finishes.
 */
class VoicePermissionActivity : ComponentActivity() {

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            VoiceChangerService.start(this)
        } else {
            Toast.makeText(this, "ต้องให้สิทธิ์ไมค์เพื่อใช้ voice changer", Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            VoiceChangerService.start(this)
            finish()
        } else {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
}
