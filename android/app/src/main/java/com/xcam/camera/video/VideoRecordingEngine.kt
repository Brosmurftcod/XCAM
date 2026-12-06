package com.xcam.camera.video

import android.content.ContentValues
import android.content.Context
import android.media.MediaRecorder
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Size
import android.view.Surface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.log10

enum class VideoQualityPreset(
    val label: String,
    val size: Size,
    val bitrateBps: Int,
    val defaultFps: Int
) {
    EXTREME_LOCK_1080P_60("Extreme Lock 1080p 60", Size(1920, 1080), 28_000_000, 60),
    EXTREME_LOCK_1080P_30("Extreme Lock 1080p 30", Size(1920, 1080), 20_000_000, 30),
    FHD_1080P_30("1080p 30", Size(1920, 1080), 18_000_000, 30),
    FHD_1080P_60("1080p 60", Size(1920, 1080), 26_000_000, 60),
    UHD_4K_30("4K 30", Size(3840, 2160), 48_000_000, 30),
    UHD_4K_60("4K 60", Size(3840, 2160), 72_000_000, 60)
}

data class RecordingState(
    val isRecording: Boolean = false,
    val elapsedSec: Long = 0L,
    val audioLevelDb: Float = -60f,
    val activePreset: VideoQualityPreset = VideoQualityPreset.FHD_1080P_30,
    val hdrTenBit: Boolean = false,
    val lastSavedUri: Uri? = null,
    val error: String? = null
)

/**
 * VideoRecordingEngine using MediaRecorder with persistent input Surface (HEVC/H.265)
 * written directly into MediaStore.Video (Scoped Storage / Android 16 compliant).
 * Supports both direct Camera2 recording and GPU-warped Horizon Lock 360° encoder Surface.
 */
class VideoRecordingEngine(private val context: Context) {

    private val _state = MutableStateFlow(RecordingState())
    val state: StateFlow<RecordingState> = _state.asStateFlow()

    private var recorder: MediaRecorder? = null
    private var outputPfd: ParcelFileDescriptor? = null
    private var pendingUri: Uri? = null
    private var meterJob: Job? = null
    private var recordStartMs: Long = 0L

    fun prepareRecordingSurface(
        preset: VideoQualityPreset,
        includeAudio: Boolean,
        orientationHintDeg: Int = 90,
        hdrTenBit: Boolean = false,
        customSize: Size? = null
    ): Result<Surface> = runCatching {
        releaseInternal()
        val videoSize = customSize ?: preset.size

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val tag = if (preset.name.startsWith("EXTREME_LOCK")) "XCAM_HL" else "XCAM_VID"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "${tag}_$stamp.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/XCAM")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }

        val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore failed to allocate video file.")
        val pfd = context.contentResolver.openFileDescriptor(uri, "rw")
            ?: error("Failed to open FileDescriptor for $uri")

        val mr = MediaRecorder(context).apply {
            if (includeAudio) setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
            setVideoSource(MediaRecorder.VideoSource.SURFACE)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setOutputFile(pfd.fileDescriptor)
            setVideoEncoder(MediaRecorder.VideoEncoder.HEVC)
            setVideoSize(videoSize.width, videoSize.height)
            setVideoFrameRate(preset.defaultFps)
            setVideoEncodingBitRate(preset.bitrateBps)
            if (includeAudio) {
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(192_000)
                setAudioSamplingRate(48_000)
            }
            setOrientationHint(orientationHintDeg)
            prepare()
        }

        pendingUri = uri
        outputPfd = pfd
        recorder = mr
        _state.value = _state.value.copy(activePreset = preset, hdrTenBit = hdrTenBit, error = null)
        mr.surface
    }

    fun start(scope: CoroutineScope) {
        val mr = recorder ?: return
        runCatching {
            mr.start()
            recordStartMs = System.currentTimeMillis()
            _state.value = _state.value.copy(isRecording = true, elapsedSec = 0L, error = null)
            meterJob?.cancel()
            meterJob = scope.launch(Dispatchers.Default) {
                while (isActive) {
                    val amp = runCatching { mr.maxAmplitude }.getOrDefault(0)
                    val db = if (amp > 0) (20.0 * log10(amp / 32767.0)).toFloat().coerceIn(-60f, 0f) else -60f
                    val sec = (System.currentTimeMillis() - recordStartMs) / 1000L
                    _state.value = _state.value.copy(elapsedSec = sec, audioLevelDb = db)
                    delay(150)
                }
            }
        }.onFailure { e ->
            _state.value = _state.value.copy(isRecording = false, error = e.message)
            releaseInternal()
        }
    }

    fun stop(): Uri? {
        meterJob?.cancel()
        meterJob = null
        val savedUri = pendingUri
        runCatching { recorder?.stop() }
        if (savedUri != null) {
            val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            runCatching { context.contentResolver.update(savedUri, done, null, null) }
        }
        releaseInternal()
        _state.value = _state.value.copy(
            isRecording = false,
            audioLevelDb = -60f,
            lastSavedUri = savedUri
        )
        return savedUri
    }

    private fun releaseInternal() {
        runCatching { recorder?.reset() }
        runCatching { recorder?.release() }
        recorder = null
        runCatching { outputPfd?.close() }
        outputPfd = null
        pendingUri = null
    }
}
