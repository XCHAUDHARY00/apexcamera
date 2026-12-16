package com.example.video

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.util.Log
import android.view.Surface
import com.example.model.CapturedMediaInfo
import com.example.model.VideoResolution
import com.example.storage.MediaStoreRepository
import com.example.storage.VideoMediaTarget
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zero-Copy Hardware Video & Audio Encoder.
 * Receives GPU-graded frames directly into MediaCodec's Input Surface via EGL,
 * muxed with 48kHz stereo AAC-LC audio into Scoped Storage MP4.
 */
class HardwareVideoEncoder(
    private val mediaStoreRepository: MediaStoreRepository
) {
    companion object {
        private const val TAG = "HardwareVideoEncoder"
        private const val AUDIO_SAMPLE_RATE = 48000
        private const val AUDIO_BITRATE = 192_000
    }

    private var videoCodec: MediaCodec? = null
    private var audioCodec: MediaCodec? = null
    private var audioRecord: AudioRecord? = null
    private var mediaMuxer: MediaMuxer? = null
    private var mediaTarget: VideoMediaTarget? = null

    private var videoTrackIndex = -1
    private var audioTrackIndex = -1
    private var muxerStarted = false
    private val muxerLock = Any()

    private val isRecording = AtomicBoolean(false)
    private var videoDrainThread: Thread? = null
    private var audioThread: Thread? = null

    @Volatile
    var inputSurface: Surface? = null
        private set

    var activeWidth: Int = 1920
        private set
    var activeHeight: Int = 1080
        private set

    fun startRecording(
        resolution: VideoResolution,
        fps: Int,
        preferHevc: Boolean = true,
        includeAudio: Boolean = true
    ): Surface? {
        if (!isRecording.compareAndSet(false, true)) return null

        // Portrait orientation video dimensions (9:16) matching handheld camera sensor output
        activeWidth = resolution.height
        activeHeight = resolution.width

        val target = mediaStoreRepository.createVideoTarget(resolution.label, fps)
        if (target == null) {
            isRecording.set(false)
            return null
        }
        mediaTarget = target

        return try {
            val mime = if (preferHevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
            val vCodec = createVideoCodecWithFallback(mime, activeWidth, activeHeight, resolution.bitrateBps, fps)
            videoCodec = vCodec
            val surface = vCodec.createInputSurface()
            inputSurface = surface
            vCodec.start()

            mediaMuxer = MediaMuxer(target.pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            videoTrackIndex = -1
            audioTrackIndex = -1
            muxerStarted = false

            if (includeAudio) {
                setupAudioPipeline()
            }

            startVideoDrainLoop(vCodec)
            if (audioCodec != null && audioRecord != null) {
                startAudioLoop()
            }
            surface
        } catch (e: Exception) {
            Log.e(TAG, "Failed starting HardwareVideoEncoder", e)
            abortCleanup()
            null
        }
    }

    private fun createVideoCodecWithFallback(
        primaryMime: String,
        width: Int,
        height: Int,
        bitrate: Int,
        fps: Int
    ): MediaCodec {
        return try {
            configureVideoCodec(primaryMime, width, height, bitrate, fps)
        } catch (e: Exception) {
            Log.w(TAG, "HEVC encoder failed ($e), falling back to H.264 AVC")
            configureVideoCodec(MediaFormat.MIMETYPE_VIDEO_AVC, width, height, bitrate, fps)
        }
    }

    private fun configureVideoCodec(
        mime: String,
        width: Int,
        height: Int,
        bitrate: Int,
        fps: Int
    ): MediaCodec {
        val format = MediaFormat.createVideoFormat(mime, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        return MediaCodec.createEncoderByType(mime).apply {
            configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
    }

    @SuppressLint("MissingPermission")
    private fun setupAudioPipeline() {
        try {
            val minBuf = AudioRecord.getMinBufferSize(
                AUDIO_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)

            val record = AudioRecord(
                MediaRecorder.AudioSource.CAMCORDER,
                AUDIO_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                return
            }

            val aFormat = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                AUDIO_SAMPLE_RATE,
                2
            ).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            val aCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                configure(aFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }
            record.startRecording()
            audioRecord = record
            audioCodec = aCodec
        } catch (e: Exception) {
            Log.w(TAG, "AudioRecord unavailable, recording video-only: ${e.message}")
            runCatching { audioRecord?.release() }
            runCatching { audioCodec?.release() }
            audioRecord = null
            audioCodec = null
        }
    }

    private fun startVideoDrainLoop(codec: MediaCodec) {
        videoDrainThread = Thread({
            val info = MediaCodec.BufferInfo()
            while (isRecording.get()) {
                val idx = try {
                    codec.dequeueOutputBuffer(info, 10_000)
                } catch (_: Exception) {
                    break
                }
                if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    synchronized(muxerLock) {
                        if (videoTrackIndex == -1) {
                            videoTrackIndex = mediaMuxer?.addTrack(codec.outputFormat) ?: -1
                            maybeStartMuxerLocked()
                        }
                    }
                } else if (idx >= 0) {
                    val buf = codec.getOutputBuffer(idx)
                    if (buf != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        synchronized(muxerLock) {
                            if (muxerStarted && videoTrackIndex >= 0) {
                                buf.position(info.offset)
                                buf.limit(info.offset + info.size)
                                mediaMuxer?.writeSampleData(videoTrackIndex, buf, info)
                            }
                        }
                    }
                    codec.releaseOutputBuffer(idx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                }
            }
        }, "VideoDrainThread").apply { start() }
    }

    private fun startAudioLoop() {
        val record = audioRecord ?: return
        val codec = audioCodec ?: return
        audioThread = Thread({
            val pcmBuf = ByteArray(4096)
            val info = MediaCodec.BufferInfo()
            val startNs = System.nanoTime()

            while (isRecording.get()) {
                val read = record.read(pcmBuf, 0, pcmBuf.size)
                if (read > 0) {
                    val inIdx = runCatching { codec.dequeueInputBuffer(5_000) }.getOrDefault(-1)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        inBuf?.clear()
                        inBuf?.put(pcmBuf, 0, read)
                        val ptsUs = (System.nanoTime() - startNs) / 1000L
                        codec.queueInputBuffer(inIdx, 0, read, ptsUs, 0)
                    }
                }
                drainAudioOutput(codec, info)
            }
        }, "AudioEncodeThread").apply { start() }
    }

    private fun drainAudioOutput(codec: MediaCodec, info: MediaCodec.BufferInfo) {
        while (true) {
            val outIdx = runCatching { codec.dequeueOutputBuffer(info, 0) }.getOrDefault(-1)
            if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized(muxerLock) {
                    if (audioTrackIndex == -1) {
                        audioTrackIndex = mediaMuxer?.addTrack(codec.outputFormat) ?: -1
                        maybeStartMuxerLocked()
                    }
                }
            } else if (outIdx >= 0) {
                val buf = codec.getOutputBuffer(outIdx)
                if (buf != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    synchronized(muxerLock) {
                        if (muxerStarted && audioTrackIndex >= 0) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            mediaMuxer?.writeSampleData(audioTrackIndex, buf, info)
                        }
                    }
                }
                codec.releaseOutputBuffer(outIdx, false)
            } else {
                break
            }
        }
    }

    private fun maybeStartMuxerLocked() {
        if (muxerStarted) return
        val hasVideo = videoTrackIndex >= 0
        val needsAudio = audioCodec != null
        val hasAudio = audioTrackIndex >= 0
        if (hasVideo && (!needsAudio || hasAudio)) {
            mediaMuxer?.start()
            muxerStarted = true
        }
    }

    fun stopRecording(): CapturedMediaInfo? {
        if (!isRecording.compareAndSet(true, false)) return null
        runCatching { videoCodec?.signalEndOfInputStream() }
        runCatching { videoDrainThread?.join(800) }
        runCatching { audioThread?.join(500) }

        val success = synchronized(muxerLock) {
            val started = muxerStarted
            if (started) {
                runCatching { mediaMuxer?.stop() }
            }
            runCatching { mediaMuxer?.release() }
            mediaMuxer = null
            muxerStarted = false
            started
        }

        releaseCodecs()
        val target = mediaTarget
        mediaTarget = null
        return target?.let { mediaStoreRepository.finalizeVideoTarget(it, success) }
    }

    private fun abortCleanup() {
        isRecording.set(false)
        releaseCodecs()
        runCatching { mediaMuxer?.release() }
        mediaMuxer = null
        mediaTarget?.let { mediaStoreRepository.finalizeVideoTarget(it, false) }
        mediaTarget = null
    }

    private fun releaseCodecs() {
        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null
        runCatching { audioCodec?.stop() }
        runCatching { audioCodec?.release() }
        audioCodec = null
        runCatching { videoCodec?.stop() }
        runCatching { videoCodec?.release() }
        videoCodec = null
        inputSurface?.release()
        inputSurface = null
    }
}
