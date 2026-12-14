package com.snakemaster

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.sin

internal class GameSoundPlayer : AutoCloseable {
    @Volatile
    var enabled = true

    private val executor = Executors.newSingleThreadExecutor()

    fun play(vararg notes: Int) {
        if (!enabled || notes.isEmpty()) return
        executor.execute {
            if (!enabled) return@execute
            val samplesPerNote = SAMPLE_RATE * NOTE_DURATION_MS / 1000
            val samples = ShortArray(samplesPerNote * notes.size)
            notes.forEachIndexed { noteIndex, frequency ->
                val offset = noteIndex * samplesPerNote
                for (index in 0 until samplesPerNote) {
                    val progress = index.toDouble() / samplesPerNote
                    val envelope = minOf(progress * 12.0, (1.0 - progress) * 9.0, 1.0)
                    val wave = sin(2.0 * PI * frequency * index / SAMPLE_RATE)
                    samples[offset + index] = (wave * envelope * AMPLITUDE).toInt().toShort()
                }
            }

            var track: AudioTrack? = null
            try {
                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_GAME)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(SAMPLE_RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(samples.size * Short.SIZE_BYTES)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                if (track.write(samples, 0, samples.size) == samples.size) track.play()
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    Thread.sleep(notes.size * NOTE_DURATION_MS.toLong())
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: RuntimeException) {
                // Audio is optional; a device audio failure must not interrupt gameplay.
            } finally {
                try {
                    track?.release()
                } catch (_: RuntimeException) {
                    // Audio cleanup must not interrupt gameplay.
                }
            }
        }
    }

    override fun close() {
        executor.shutdownNow()
    }

    private companion object {
        const val SAMPLE_RATE = 22_050
        const val NOTE_DURATION_MS = 90
        const val AMPLITUDE = 7_000.0
    }
}
