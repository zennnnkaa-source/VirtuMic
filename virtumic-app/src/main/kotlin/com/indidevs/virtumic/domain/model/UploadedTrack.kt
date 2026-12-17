package com.indidevs.virtumic.domain.model

data class UploadedTrack(
    val id: String,
    val displayName: String,
    val storedFileName: String,
    val sizeBytes: Long,
    val addedAtMillis: Long
)
