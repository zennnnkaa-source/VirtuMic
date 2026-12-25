package com.indidevs.virtumic.domain.model

data class UploadedTrack(
    val id: String,
    val displayName: String,
    val storedFileName: String,
    val sizeBytes: Long,
    val addedAtMillis: Long,
    val tags: Set<String> = emptySet()
) {
    fun hasTag(tag: String): Boolean = tag in tags

    companion object {
        const val TAG_RECORD = "record"
    }
}
