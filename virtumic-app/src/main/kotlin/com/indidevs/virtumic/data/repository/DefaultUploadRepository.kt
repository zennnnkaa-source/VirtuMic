package com.indidevs.virtumic.data.repository

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.indidevs.virtumic.domain.model.UploadedTrack
import com.indidevs.virtumic.domain.repository.UploadRepository
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Keeps uploaded songs in app-private storage so they survive permission and URI changes.
 * The index is a small JSON file; audio bytes are copied next to it.
 */
class DefaultUploadRepository(private val context: Context) : UploadRepository {

    companion object {
        private const val TAG = "UploadRepository"
        private const val DIR_NAME = "uploads"
        private const val INDEX_NAME = "index.json"
    }

    private val dir: File = File(context.filesDir, DIR_NAME).apply { mkdirs() }
    private val indexFile: File = File(dir, INDEX_NAME)
    private val mutex = Mutex()

    private val _tracks = MutableStateFlow(readIndex())
    override val tracks: StateFlow<List<UploadedTrack>> = _tracks.asStateFlow()

    override suspend fun addFromUris(uris: List<Uri>): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            var added = 0
            val current = _tracks.value.toMutableList()
            for (uri in uris) {
                try {
                    val name = queryDisplayName(uri) ?: "Audio ${System.currentTimeMillis()}"
                    val id = UUID.randomUUID().toString()
                    val ext = name.substringAfterLast('.', "")
                        .takeIf { it.isNotBlank() && it.length <= 5 }
                    val stored = if (ext != null) "$id.$ext" else id
                    val target = File(dir, stored)
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        target.outputStream().use { output -> input.copyTo(output) }
                    } ?: throw IllegalStateException("Cannot open $uri")

                    current.add(
                        UploadedTrack(
                            id = id,
                            displayName = name.substringBeforeLast('.', name).ifBlank { name },
                            storedFileName = stored,
                            sizeBytes = target.length(),
                            addedAtMillis = System.currentTimeMillis()
                        )
                    )
                    added++
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to import $uri", e)
                }
            }
            if (added > 0) commit(current)
            added
        }
    }

    override suspend fun rename(id: String, newName: String): Boolean = withContext(Dispatchers.IO) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return@withContext false
        mutex.withLock {
            val updated = _tracks.value.map { if (it.id == id) it.copy(displayName = trimmed) else it }
            if (updated == _tracks.value) return@withLock false
            commit(updated)
            true
        }
    }

    override suspend fun delete(id: String): Unit = withContext(Dispatchers.IO) {
        mutex.withLock {
            val target = _tracks.value.firstOrNull { it.id == id } ?: return@withLock
            File(dir, target.storedFileName).delete()
            commit(_tracks.value.filterNot { it.id == id })
        }
    }

    override fun fileFor(track: UploadedTrack): File = File(dir, track.storedFileName)

    override suspend fun importRecording(file: File, displayName: String): UploadedTrack? =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                try {
                    if (!file.exists()) return@withLock null
                    val id = UUID.randomUUID().toString()
                    val stored = "$id.wav"
                    val target = File(dir, stored)
                    if (!file.renameTo(target)) {
                        file.copyTo(target, overwrite = true)
                        file.delete()
                    }
                    val track = UploadedTrack(
                        id = id,
                        displayName = displayName.ifBlank { "Recording" },
                        storedFileName = stored,
                        sizeBytes = target.length(),
                        addedAtMillis = System.currentTimeMillis(),
                        tags = setOf(UploadedTrack.TAG_RECORD)
                    )
                    commit(_tracks.value + track)
                    track
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to import recording", e)
                    null
                }
            }
        }

    private fun queryDisplayName(uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (cursor.moveToFirst() && index != -1) cursor.getString(index) else null
            }

    private fun commit(list: List<UploadedTrack>) {
        val array = JSONArray()
        list.forEach { track ->
            array.put(
                JSONObject()
                    .put("id", track.id)
                    .put("name", track.displayName)
                    .put("file", track.storedFileName)
                    .put("size", track.sizeBytes)
                    .put("added", track.addedAtMillis)
                    .put("tags", JSONArray(track.tags.toList()))
            )
        }
        indexFile.writeText(array.toString())
        _tracks.value = list
    }

    private fun readIndex(): List<UploadedTrack> {
        if (!indexFile.exists()) return emptyList()
        return try {
            val array = JSONArray(indexFile.readText())
            List(array.length()) { i ->
                val obj = array.getJSONObject(i)
                UploadedTrack(
                    id = obj.getString("id"),
                    displayName = obj.getString("name"),
                    storedFileName = obj.getString("file"),
                    sizeBytes = obj.optLong("size"),
                    addedAtMillis = obj.optLong("added"),
                    tags = obj.optJSONArray("tags")?.let { arr ->
                        List(arr.length()) { arr.getString(it) }.toSet()
                    } ?: emptySet()
                )
            }.filter { File(dir, it.storedFileName).exists() }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read upload index", e)
            emptyList()
        }
    }
}
