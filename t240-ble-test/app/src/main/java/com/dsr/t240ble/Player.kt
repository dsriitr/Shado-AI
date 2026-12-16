package com.dsr.t240ble

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.io.File

data class PlayerUi(
    val file: File? = null,
    val playing: Boolean = false,
    val positionSec: Long = 0,
    val durationSec: Long = 0,
)

/**
 * Plays a recorder file by decoding it slot by slot straight into an AudioTrack — nothing
 * is converted on disk. One recording at a time.
 */
object Player {
    @Volatile private var thread: Thread? = null
    @Volatile private var stopReq = false
    @Volatile private var paused = false
    @Volatile private var seekSlot = -1

    private fun set(f: (PlayerUi) -> PlayerUi) = T150.updateUi { it.copy(player = f(it.player)) }

    fun play(f: File) {
        val cur = T150.ui.value.player
        if (cur.file == f && thread != null) { paused = false; set { it.copy(playing = true) }; return }
        stop()
        stopReq = false; paused = false; seekSlot = -1
        val slots = RecorderAudio.slotCount(f)
        set { PlayerUi(f, playing = true, positionSec = 0, durationSec = slots / 50L) }
        thread = Thread({ run(f) }, "player").apply { isDaemon = true; start() }
    }

    fun pause() { paused = true; set { it.copy(playing = false) } }

    fun seek(fraction: Float) {
        val f = T150.ui.value.player.file ?: return
        seekSlot = (RecorderAudio.slotCount(f) * fraction.coerceIn(0f, 1f)).toInt()
    }

    fun stop() {
        stopReq = true
        thread?.let { try { it.join(500) } catch (_: InterruptedException) {} }
        thread = null
        set { PlayerUi() }
    }

    private fun run(f: File) {
        val bytes = try { f.readBytes() } catch (e: Exception) { T150.log("!! can't read ${f.name}: $e"); set { PlayerUi() }; return }
        val minBuf = AudioTrack.getMinBufferSize(RecorderAudio.RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RecorderAudio.RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(minBuf, RecorderAudio.RATE))   // ~0.5 s
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        var dec = RecorderAudio.Decoder()
        val pcm = ShortArray(5760)
        var slot = 0
        val total = bytes.size / RecorderAudio.SLOT
        var lastSec = -1L
        try {
            track.play()
            while (!stopReq && slot < total) {
                if (seekSlot >= 0) {
                    slot = seekSlot.coerceIn(0, total - 1); seekSlot = -1
                    track.pause(); track.flush(); track.play()
                    dec = RecorderAudio.Decoder()
                }
                if (paused) {
                    if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.pause()
                    Thread.sleep(50); continue
                } else if (track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play()
                val n = dec.slot(bytes, slot * RecorderAudio.SLOT, pcm)
                track.write(pcm, 0, n)
                slot++
                val sec = slot / 50L
                if (sec != lastSec) { lastSec = sec; set { it.copy(positionSec = sec) } }
            }
            if (!stopReq) Thread.sleep(400)   // let the buffer drain
        } catch (e: Exception) {
            T150.log("!! playback error: $e")
        } finally {
            try { track.stop() } catch (_: Exception) {}
            track.release()
            if (!stopReq) set { PlayerUi() }
        }
    }
}
