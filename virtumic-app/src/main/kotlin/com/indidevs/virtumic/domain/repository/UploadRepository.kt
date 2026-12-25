package com.indidevs.virtumic.domain.repository

import android.net.Uri
import com.indidevs.virtumic.domain.model.UploadedTrack
import java.io.File
import kotlinx.coroutines.flow.StateFlow

interface UploadRepository {
    val tracks: StateFlow<List<UploadedTrack>>

    /** Copies the picked documents into app storage. Returns how many were imported. */
    suspend fun addFromUris(uris: List<Uri>): Int

    /** Renames a track. Returns false when the name is blank or nothing changed. */
    suspend fun rename(id: String, newName: String): Boolean

    suspend fun delete(id: String)

    fun fileFor(track: UploadedTrack): File

    /** Moves a finished recording into the library with the "record" tag. Returns null on failure. */
    suspend fun importRecording(file: File, displayName: String): UploadedTrack?
}
