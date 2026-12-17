package com.indidevs.virtumic.streaming

import android.content.Context
import android.net.Uri
import android.util.Log
import com.indidevs.virtumic.domain.model.AudioSource
import com.indidevs.virtumic.domain.model.UploadedTrack
import com.indidevs.virtumic.domain.repository.AudioMetadataRepository
import com.indidevs.virtumic.domain.repository.SettingsRepository
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * App-wide owner of the single active [StreamingJob].
 * The Start tab, the Upload tab and the floating menu all go through here, so only one
 * stream is ever connected to the mic session at a time.
 */
class StreamSession(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val audioMetadataRepository: AudioMetadataRepository,
    private val serviceClass: Class<*>,
    private val scope: CoroutineScope
) {
    companion object {
        private const val TAG = "VMicStreamSession"
    }

    data class State(
        val isStreaming: Boolean = false,
        val activeTrackId: String? = null,
        val isAutoReplayEnabled: Boolean = false
    )

    sealed interface Event {
        data object Completed : Event
        data class Failed(val error: Throwable) : Event
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 8)
    val events: SharedFlow<Event> = _events.asSharedFlow()

    private var job: StreamingJob? = null
    private var startJob: Job? = null

    init {
        scope.launch {
            val enabled = settingsRepository.isAutoReplayEnabled()
            _state.update { it.copy(isAutoReplayEnabled = enabled) }
        }
    }

    /** Starts [source], replacing whatever is currently streaming. */
    fun start(source: AudioSource, trackId: String?, playAutomatically: Boolean) {
        startJob?.cancel()
        startJob = scope.launch {
            teardown()
            try {
                val jobInstance = buildJob(source)
                jobInstance.start(playAutomatically = playAutomatically)
                job = jobInstance
                _state.update { it.copy(isStreaming = true, activeTrackId = trackId) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start streaming", e)
                _state.update { it.copy(isStreaming = false, activeTrackId = null) }
                _events.emit(Event.Failed(e))
            }
        }
    }

    /** Plays an uploaded track from its stored file. */
    fun playTrack(track: UploadedTrack, file: File) {
        scope.launch {
            val info = audioMetadataRepository.getFileSourceInfo(Uri.fromFile(file))
            if (info == null) {
                _events.emit(Event.Failed(IllegalStateException("Cannot read ${track.displayName}")))
                return@launch
            }
            start(
                source = AudioSource.File(info.copy(fileName = track.displayName)),
                trackId = track.id,
                playAutomatically = true
            )
        }
    }

    fun stop() {
        startJob?.cancel()
        scope.launch { teardown() }
    }

    /** Applies live to a running stream without reconnecting, so the mic session stays up. */
    fun setAutoReplay(enabled: Boolean) {
        _state.update { it.copy(isAutoReplayEnabled = enabled) }
        job?.setAutoReplay(enabled)
        scope.launch { settingsRepository.setAutoReplayEnabled(enabled) }
    }

    private suspend fun teardown() {
        job?.stop()
        job = null
        _state.update { it.copy(isStreaming = false, activeTrackId = null) }
    }

    private suspend fun buildJob(source: AudioSource): StreamingJob {
        val preferred = settingsRepository.getPreferredFormat()
        lateinit var created: StreamingJob
        created = StreamingJob(
            context = context,
            source = source,
            serviceClass = serviceClass,
            preferredSampleRate = preferred.sampleRate,
            preferredChannelMask = preferred.channelMask,
            isMatchSampleRateEnabled = settingsRepository.isMatchSampleRateEnabled(),
            isMatchChannelsEnabled = settingsRepository.isMatchChannelsEnabled(),
            isAutoReplayEnabled = _state.value.isAutoReplayEnabled,
            notificationConfig = settingsRepository.getNotificationCustomization(),
            onJobError = { error ->
                scope.launch {
                    // Ignore callbacks from a job that has already been replaced.
                    if (job === created) {
                        teardown()
                        _events.emit(Event.Failed(error))
                    }
                }
            },
            onJobCompleted = {
                scope.launch {
                    if (job === created) {
                        teardown()
                        _events.emit(Event.Completed)
                    }
                }
            }
        )
        return created
    }
}
