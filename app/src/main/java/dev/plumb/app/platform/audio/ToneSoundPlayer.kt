package dev.plumb.app.platform.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import dev.plumb.app.ui.plumb.SoundCue
import dev.plumb.app.ui.plumb.SoundPlayer
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/**
 * Synthesised feedback tones (no audio assets). One static [AudioTrack] per cue, built once.
 * Any audio failure is logged and the app carries on silently.
 */
class ToneSoundPlayer : SoundPlayer {
    private val tracks: Map<SoundCue, AudioTrack> = runCatching {
        SoundCue.entries.associateWith { build(pcm(it)) }
    }.onFailure { Log.w(TAG, "audio unavailable", it) }.getOrDefault(emptyMap())

    override fun play(cue: SoundCue) {
        val t = tracks[cue] ?: return
        runCatching {
            if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.stop()
            t.reloadStaticData()
            t.play()
        }.onFailure { Log.w(TAG, "play $cue failed", it) }
    }

    override fun release() {
        tracks.values.forEach { runCatching { it.release() } }
    }

    private fun build(data: ShortArray): AudioTrack {
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(data.size * 2)
            .build()
        track.write(data, 0, data.size)
        return track
    }

    /** A note: frequency in Hz, start and length in seconds, decay rate, loudness 0..1. */
    private data class Note(val hz: Double, val at: Double, val len: Double, val decay: Double, val gain: Double)

    private fun pcm(cue: SoundCue): ShortArray {
        val notes = when (cue) {
            // Soft "snap": a bright click over a low thump.
            SoundCue.PLACE -> listOf(Note(1400.0, 0.0, 0.05, 60.0, 0.35), Note(190.0, 0.0, 0.09, 30.0, 0.6))
            // Two falling tones.
            SoundCue.WARN -> listOf(Note(520.0, 0.0, 0.11, 12.0, 0.45), Note(390.0, 0.12, 0.16, 10.0, 0.45))
            SoundCue.TICK -> listOf(Note(2100.0, 0.0, 0.025, 120.0, 0.3))
            // Rising pair.
            SoundCue.STEP -> listOf(Note(880.0, 0.0, 0.08, 18.0, 0.35), Note(1320.0, 0.07, 0.12, 14.0, 0.35))
            // Short arpeggio.
            SoundCue.DONE -> listOf(
                Note(660.0, 0.0, 0.12, 10.0, 0.3),
                Note(880.0, 0.08, 0.14, 9.0, 0.3),
                Note(1320.0, 0.16, 0.24, 7.0, 0.3),
            )
        }
        val total = notes.maxOf { it.at + it.len }
        val out = DoubleArray((total * RATE).toInt() + 1)
        for (n in notes) {
            val start = (n.at * RATE).toInt()
            val count = (n.len * RATE).toInt()
            for (i in 0 until count) {
                val t = i.toDouble() / RATE
                val attack = min(1.0, t / ATTACK_S)
                val release = min(1.0, (n.len - t) / RELEASE_S)
                val env = attack * release * exp(-n.decay * t)
                val w = 2 * PI * n.hz * t
                out[start + i] += n.gain * env * (sin(w) + 0.25 * sin(2 * w))
            }
        }
        return ShortArray(out.size) { (out[it].coerceIn(-1.0, 1.0) * VOLUME * Short.MAX_VALUE).toInt().toShort() }
    }

    private companion object {
        const val TAG = "PlumbAudio"
        const val RATE = 44_100
        const val ATTACK_S = 0.003
        const val RELEASE_S = 0.01
        const val VOLUME = 0.5
    }
}
