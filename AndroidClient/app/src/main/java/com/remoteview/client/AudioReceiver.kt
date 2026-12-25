package com.remoteview.client

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

data class AudioBufferStats(
    val queuedTrackMs: Int,
    val trackBufferMs: Int,
    val trackCapacityMs: Int,
    val queuedSocketMs: Int,
    val captureToTrackMs: Int
)

class AudioReceiver(
    private val host: HostInfo,
    private val onBufferStatsUpdated: (AudioBufferStats) -> Unit
) {
    @Volatile
    private var stopping = false
    @Volatile
    private var socket: Socket? = null
    private val worker = Thread(::receive, "RemoteView Audio")

    fun start() {
        worker.start()
    }

    fun stop() {
        stopping = true
        socket?.close()
    }

    private fun receive() {
        val currentSocket = Socket()
        socket = currentSocket
        var audioTrack: AudioTrack? = null
        try {
            if (stopping) {
                return
            }
            currentSocket.connect(
                InetSocketAddress(HostAddress.resolveIpv4(host.address), AUDIO_PORT),
                CONNECT_TIMEOUT_MS
            )
            if (stopping) {
                return
            }
            currentSocket.tcpNoDelay = true

            val input = DataInputStream(currentSocket.getInputStream())
            val magic = ByteArray(STREAM_MAGIC.size)
            input.readFully(magic)
            if (!magic.contentEquals(STREAM_MAGIC)) {
                throw IOException("Đầu stream audio từ Host không hợp lệ.")
            }

            val sampleRate = input.readInt()
            val channels = input.readInt()
            if (sampleRate !in MIN_SAMPLE_RATE..MAX_SAMPLE_RATE || channels !in 1..2) {
                throw IOException("Định dạng âm thanh từ Host không hợp lệ.")
            }

            val channelMask = if (channels == 1) {
                AudioFormat.CHANNEL_OUT_MONO
            } else {
                AudioFormat.CHANNEL_OUT_STEREO
            }
            val minimumBufferSize = AudioTrack.getMinBufferSize(
                sampleRate,
                channelMask,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minimumBufferSize <= 0) {
                throw IOException("Android không hỗ trợ định dạng âm thanh $sampleRate Hz.")
            }

            audioTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(channelMask)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setBufferSizeInBytes(
                    maxOf(
                        minimumBufferSize,
                        bytesForDuration(sampleRate, channels, TRACK_BUFFER_TARGET_MS)
                    )
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            if (audioTrack.state != AudioTrack.STATE_INITIALIZED) {
                throw IOException("Không khởi tạo được đầu phát âm thanh Android.")
            }
            val bytesPerFrame = channels * BYTES_PER_SAMPLE
            val bytesPerSecond = sampleRate.toLong() * bytesPerFrame
            val startupBufferSize = bytesForDuration(sampleRate, channels, STARTUP_BUFFER_MS)
            var bufferedBytes = 0
            var framesSubmitted = 0L
            var latestCapturedFrames = 0L
            while (bufferedBytes < startupBufferSize && !stopping) {
                val packet = readPcmPacket(input, channels)
                writeFully(audioTrack, packet.pcm)
                bufferedBytes += packet.pcm.size
                framesSubmitted += packet.pcm.size / bytesPerFrame
                latestCapturedFrames = packet.capturedFrames
            }
            if (stopping) {
                return
            }
            audioTrack.play()
            reportBufferStats(
                audioTrack,
                input,
                sampleRate,
                bytesPerSecond,
                framesSubmitted,
                latestCapturedFrames
            )
            var lastBufferStatsAt = System.nanoTime()
            val actualBufferMs = audioTrack.bufferSizeInFrames * 1_000L / sampleRate
            Log.i(
                TAG,
                "Đang phát âm thanh Host: ${sampleRate}Hz, $channels kênh, " +
                    "buffer ${actualBufferMs}ms, prebuffer ${STARTUP_BUFFER_MS}ms"
            )

            while (!stopping) {
                val packet = readPcmPacket(input, channels)
                writeFully(audioTrack, packet.pcm)
                framesSubmitted += packet.pcm.size / bytesPerFrame
                latestCapturedFrames = packet.capturedFrames
                val now = System.nanoTime()
                if (now - lastBufferStatsAt >= BUFFER_STATS_INTERVAL_NS) {
                    reportBufferStats(
                        audioTrack,
                        input,
                        sampleRate,
                        bytesPerSecond,
                        framesSubmitted,
                        latestCapturedFrames
                    )
                    lastBufferStatsAt = now
                }
            }
        } catch (ex: IOException) {
            if (!stopping) {
                Log.w(TAG, "Không nhận được âm thanh từ Host", ex)
            }
        } catch (ex: SecurityException) {
            if (!stopping) {
                Log.e(TAG, "Không có quyền phát âm thanh", ex)
            }
        } catch (ex: IllegalArgumentException) {
            if (!stopping) {
                Log.e(TAG, "Định dạng âm thanh không được Android hỗ trợ", ex)
            }
        } catch (ex: IllegalStateException) {
            if (!stopping) {
                Log.w(TAG, "Không nhận được âm thanh từ Host", ex)
            }
        } finally {
            audioTrack?.let { track ->
                if (track.state == AudioTrack.STATE_INITIALIZED) {
                    try {
                        track.stop()
                    } catch (_: IllegalStateException) {
                    }
                }
                track.release()
            }
            currentSocket.close()
            socket = null
        }
    }

    private fun writeFully(track: AudioTrack, pcm: ByteArray) {
        var offset = 0
        while (offset < pcm.size && !stopping) {
            val written = track.write(
                pcm,
                offset,
                pcm.size - offset,
                AudioTrack.WRITE_BLOCKING
            )
            if (written <= 0) {
                throw IOException("Android không phát được gói âm thanh (mã $written).")
            }
            offset += written
        }
    }

    private fun readPcmPacket(input: DataInputStream, channels: Int): ReceivedAudioPacket {
        val length = input.readInt()
        if (length !in 1..MAX_CHUNK_SIZE || length % (channels * BYTES_PER_SAMPLE) != 0) {
            throw IOException("Gói âm thanh từ Host có kích thước không hợp lệ.")
        }
        val capturedFrames = input.readLong()
        if (capturedFrames < 0) {
            throw IOException("Mốc frame audio từ Host không hợp lệ.")
        }
        return ReceivedAudioPacket(ByteArray(length).also(input::readFully), capturedFrames)
    }

    private fun bytesForDuration(sampleRate: Int, channels: Int, durationMs: Int): Int {
        val frames = sampleRate.toLong() * durationMs / 1_000
        return (frames * channels * BYTES_PER_SAMPLE).toInt()
    }

    private fun reportBufferStats(
        track: AudioTrack,
        input: DataInputStream,
        sampleRate: Int,
        bytesPerSecond: Long,
        framesSubmitted: Long,
        capturedFrames: Long
    ) {
        val playedFrames = track.playbackHeadPosition.toLong() and UINT_MASK
        val queuedFrames = (framesSubmitted - playedFrames).coerceAtLeast(0)
        val queuedTrackMs = (queuedFrames * 1_000 / sampleRate).toInt()
        val trackBufferMs = track.bufferSizeInFrames * 1_000L / sampleRate
        val trackCapacityMs = track.bufferCapacityInFrames * 1_000L / sampleRate
        val queuedSocketMs = (input.available().toLong() * 1_000 / bytesPerSecond).toInt()
        val captureLagFrames = (capturedFrames - playedFrames).coerceAtLeast(0)
        val captureToTrackMs = (captureLagFrames * 1_000 / sampleRate).toInt()
        onBufferStatsUpdated(
            AudioBufferStats(
                queuedTrackMs = queuedTrackMs,
                trackBufferMs = trackBufferMs.toInt(),
                trackCapacityMs = trackCapacityMs.toInt(),
                queuedSocketMs = queuedSocketMs,
                captureToTrackMs = captureToTrackMs
            )
        )
    }

    private data class ReceivedAudioPacket(
        val pcm: ByteArray,
        val capturedFrames: Long
    )

    private companion object {
        const val TAG = "RemoteView.Audio"
        const val AUDIO_PORT = 5004
        const val CONNECT_TIMEOUT_MS = 5_000
        const val MIN_SAMPLE_RATE = 8_000
        const val MAX_SAMPLE_RATE = 192_000
        const val MAX_CHUNK_SIZE = 262_144
        const val BYTES_PER_SAMPLE = 2
        const val TRACK_BUFFER_TARGET_MS = 80
        const val STARTUP_BUFFER_MS = 40
        const val BUFFER_STATS_INTERVAL_NS = 250_000_000L
        const val UINT_MASK = 0xFFFF_FFFFL
        val STREAM_MAGIC = byteArrayOf(0x52, 0x56, 0x41, 0x45)
    }
}
