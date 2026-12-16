package com.dsr.t240ble

import io.github.jaredmdobson.concentus.OpusDecoder
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The recorder's audio format, worked out on real recordings (tone test + speech, verified
 * by ear): the file is a sequence of 80-byte slots, one per 20 ms. Each slot is
 *   'K'(0x4B) | flags | pad | Opus packet without its first (TOC) byte | pad zero bytes
 * where flags bit 0x40 says the pad byte is present (without it, the packet fills bytes 2..79).
 * The missing TOC is always 0x48: SILK wideband, 20 ms, mono, one frame. Put it back and the
 * packet is standard Opus.
 */
object RecorderAudio {
    const val RATE = 16_000
    const val SLOT = 80
    const val SAMPLES_PER_SLOT = 320          // 20 ms at 16 kHz
    private const val TOC: Byte = 0x48

    fun slotCount(f: File) = (f.length() / SLOT).toInt()

    /** The standard Opus packet inside one slot. */
    fun packet(b: ByteArray, off: Int): ByteArray {
        val hasPad = (b[off + 1].toInt() and 0x40) != 0
        val start = if (hasPad) off + 3 else off + 2
        val end = if (hasPad) (start + 77 - (b[off + 2].toInt() and 0xFF)).coerceIn(start, off + SLOT) else off + SLOT
        val p = ByteArray(1 + end - start)
        p[0] = TOC
        System.arraycopy(b, start, p, 1, end - start)
        return p
    }

    /** Stateful decoder for one stream; a bad slot becomes 20 ms of silence. */
    class Decoder {
        private val d = OpusDecoder(RATE, 1)
        private val buf = ShortArray(5760)
        var errors = 0
            private set

        /** Decodes the slot at [off] into [out] (at least 320 samples); returns samples written. */
        fun slot(b: ByteArray, off: Int, out: ShortArray): Int {
            val p = packet(b, off)
            val n = try { d.decode(p, 0, p.size, buf, 0, buf.size, false) } catch (_: Throwable) { -1 }
            if (n <= 0) { errors++; java.util.Arrays.fill(out, 0, SAMPLES_PER_SLOT, 0); return SAMPLES_PER_SLOT }
            System.arraycopy(buf, 0, out, 0, n)
            return n
        }
    }

    /** Whole-file conversion to a 16 kHz mono 16-bit WAV. */
    fun toWav(src: File, dst: File) {
        val bytes = src.readBytes()
        val dec = Decoder()
        val pcm = ShortArray(5760)
        dst.parentFile?.mkdirs()
        RandomAccessFile(dst, "rw").use { out ->
            out.setLength(0)
            out.write(ByteArray(44))
            var dataLen = 0
            val bb = ByteBuffer.allocate(5760 * 2).order(ByteOrder.LITTLE_ENDIAN)
            var off = 0
            while (off + SLOT <= bytes.size) {
                val n = dec.slot(bytes, off, pcm)
                bb.clear()
                for (i in 0 until n) bb.putShort(pcm[i])
                out.write(bb.array(), 0, n * 2)
                dataLen += n * 2
                off += SLOT
            }
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()); putInt(36 + dataLen); put("WAVE".toByteArray())
                put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(RATE); putInt(RATE * 2)
                putShort(2); putShort(16); put("data".toByteArray()); putInt(dataLen)
            }
            out.seek(0); out.write(h.array())
        }
    }
}
