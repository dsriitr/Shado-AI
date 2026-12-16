package com.dsr.t240ble

import io.github.jaredmdobson.concentus.OpusDecoder
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.sqrt

/**
 * Works out the recorder's .opus framing by decoding it several ways and comparing each
 * result with the WAV the recorder saved of the same recording. Only runs when given a pair:
 *   ./gradlew testDebugUnitTest --tests '*FormatProbe*' -Dprobe.dir=/path/with/files
 * where the folder holds X.opus and X.WAV. A correct decode tracks the WAV's loudness over
 * time closely (correlation near 1); a wrong one doesn't.
 */
class FormatProbe {

    @Test fun probe() {
        val dir = File(System.getProperty("probe.dir") ?: "")
        assumeTrue("set -Dprobe.dir to run", dir.isDirectory)
        val pairs = dir.listFiles()!!.filter { it.name.endsWith(".opus", true) }.mapNotNull { o ->
            dir.listFiles()!!.firstOrNull { it.name.equals(o.nameWithoutExtension + ".WAV", true) }?.let { o to it }
        }
        assumeTrue("no .opus/.WAV pairs in $dir", pairs.isNotEmpty())
        val out = StringBuilder()
        for ((opus, wav) in pairs) {
            out.append("=== ${opus.name} (${opus.length()} B) vs ${wav.name} (${wav.length()} B)\n")
            val ref = wavPcm(wav.readBytes(), out)
            val refEnv = envelope(ref)
            val slots = opus.readBytes().toList().chunked(80).map { it.toByteArray() }.filter { it.size == 80 }
            out.append("slots=${slots.size} (${slots.size * 20} ms at 20 ms/slot), wav ${ref.size / 16} ms\n")

            val candidates = linkedMapOf<String, List<ByteArray>>(
                "A: s[3 .. 3+77-pad]" to slots.map { s -> packet(s, 3, 77) },
                "B: s[2 .. 2+78-pad]" to slots.map { s -> packet(s, 2, 78) },
                "C: s[3 .. 80]" to slots.map { s -> s.copyOfRange(3, 80) },
            )
            for (cfg in listOf(1, 9, 3, 11, 0, 8)) {        // SILK NB/WB 10..60 ms, mono, one frame
                val toc = (cfg shl 3).toByte()
                candidates["D$cfg: TOC 0x%02X + s[3 .. 3+77-pad]".format(toc)] = slots.map { s -> byteArrayOf(toc) + packet(s, 3, 77) }
            }
            for ((name, packets) in candidates) {
                val (pcm, errors) = decode(packets)
                val env = envelope(pcm)
                val (corr, lag) = bestCorrelation(refEnv, env)
                out.append("%-34s errors=%4d/%d  samples=%7d  envelope corr=%.3f (lag %d frames)\n"
                    .format(name, errors, packets.size, pcm.size, corr, lag))
            }
        }
        File(dir, "probe-result.txt").writeText(out.toString())
        println(out)
    }

    private fun packet(s: ByteArray, start: Int, span: Int): ByteArray {
        val pad = s[2].toInt() and 0xFF
        val hasPad = (s[1].toInt() and 0x40) != 0
        return if (!hasPad) s.copyOfRange(2, 80)                       // "4B 01": no pad byte
        else s.copyOfRange(start, (start + span - pad).coerceIn(start, 80))
    }

    private fun decode(packets: List<ByteArray>): Pair<ShortArray, Int> {
        val dec = OpusDecoder(16000, 1)
        val buf = ShortArray(5760)
        val all = ArrayList<Short>(packets.size * 320)
        var errors = 0
        for (p in packets) {
            val n = try { dec.decode(p, 0, p.size, buf, 0, 5760, false) } catch (e: Throwable) { -1 }
            if (n <= 0) { errors++; repeat(320) { all.add(0) } } else for (i in 0 until n) all.add(buf[i])
        }
        return all.toShortArray() to errors
    }

    /** 16-bit PCM from a WAV, skipping its header (first "data" chunk). */
    private fun wavPcm(b: ByteArray, out: StringBuilder): ShortArray {
        var i = 12
        var rate = 0; var ch = 0; var bits = 0
        while (i + 8 <= b.size) {
            val id = String(b, i, 4)
            val len = (b[i + 4].toInt() and 0xFF) or ((b[i + 5].toInt() and 0xFF) shl 8) or
                ((b[i + 6].toInt() and 0xFF) shl 16) or ((b[i + 7].toInt() and 0xFF) shl 24)
            if (id == "fmt ") {
                ch = (b[i + 10].toInt() and 0xFF)
                rate = (b[i + 12].toInt() and 0xFF) or ((b[i + 13].toInt() and 0xFF) shl 8) or ((b[i + 14].toInt() and 0xFF) shl 16)
                bits = b[i + 22].toInt() and 0xFF
            }
            if (id == "data") {
                out.append("wav: $rate Hz, $ch ch, $bits bit, ${len} data bytes\n")
                val n = minOf(len, b.size - i - 8) / 2
                return ShortArray(n) { k -> ((b[i + 8 + 2 * k].toInt() and 0xFF) or (b[i + 9 + 2 * k].toInt() shl 8)).toShort() }
            }
            i += 8 + len + (len and 1)
        }
        out.append("wav: no data chunk found\n")
        return ShortArray(0)
    }

    /** RMS per 20 ms (320 samples at 16 kHz). */
    private fun envelope(pcm: ShortArray): DoubleArray =
        DoubleArray(pcm.size / 320) { f ->
            var s = 0.0
            for (k in 0 until 320) { val v = pcm[f * 320 + k].toDouble(); s += v * v }
            sqrt(s / 320)
        }

    private fun bestCorrelation(a: DoubleArray, b: DoubleArray): Pair<Double, Int> {
        var best = -1.0; var bestLag = 0
        for (lag in -25..25) {
            val xs = ArrayList<Double>(); val ys = ArrayList<Double>()
            for (i in a.indices) { val j = i + lag; if (j in b.indices) { xs.add(a[i]); ys.add(b[j]) } }
            if (xs.size < 20) continue
            val c = pearson(xs, ys)
            if (c > best) { best = c; bestLag = lag }
        }
        return best to bestLag
    }

    private fun pearson(x: List<Double>, y: List<Double>): Double {
        val mx = x.average(); val my = y.average()
        var num = 0.0; var dx = 0.0; var dy = 0.0
        for (i in x.indices) { num += (x[i] - mx) * (y[i] - my); dx += (x[i] - mx) * (x[i] - mx); dy += (y[i] - my) * (y[i] - my) }
        return if (dx == 0.0 || dy == 0.0) 0.0 else num / sqrt(dx * dy)
    }

}

/**
 * Same idea without a WAV: the recording is of a known signal (1 kHz then 2 kHz tones played
 * next to the recorder). A correct decode concentrates energy at those frequencies; a wrong
 * one smears it. Run with -Dprobe.tone=/path/to/recording.opus
 */
class ToneProbe {
    @Test fun probe() {
        val f = File(System.getProperty("probe.tone") ?: "")
        assumeTrue("set -Dprobe.tone to run", f.isFile)
        val slots = f.readBytes().toList().chunked(80).map { it.toByteArray() }.filter { it.size == 80 }
        val out = StringBuilder("=== ${f.name}: ${slots.size} slots\n")
        val ka = slots.count { it[0] == 0x4B.toByte() }
        out.append("slots starting 0x4B: $ka; second-byte values: ${slots.groupingBy { it[1].toInt() and 0xFF }.eachCount()}\n")
        fun pk(s: ByteArray, start: Int, span: Int): ByteArray {
            val hasPad = (s[1].toInt() and 0x40) != 0
            val pad = s[2].toInt() and 0xFF
            return if (!hasPad) s.copyOfRange(2, 80) else s.copyOfRange(start, (start + span - pad).coerceIn(start, 80))
        }
        val cands = linkedMapOf<String, List<ByteArray>>(
            "A: s[3 .. 3+77-pad]" to slots.map { pk(it, 3, 77) },
            "B: s[2 .. 2+78-pad]" to slots.map { pk(it, 2, 78) },
            "C: s[3 .. 80]" to slots.map { it.copyOfRange(3, 80) },
        )
        for (cfg in listOf(0, 1, 2, 3, 8, 9, 10, 11)) {
            val toc = (cfg shl 3).toByte()
            cands["D$cfg: TOC 0x%02X + A".format(toc)] = slots.map { byteArrayOf(toc) + pk(it, 3, 77) }
        }
        for (rate in listOf(16000, 8000)) for ((name, packets) in cands) {
            val dec = OpusDecoder(rate, 1)
            val buf = ShortArray(5760)
            val pcm = ArrayList<Short>()
            var errors = 0
            for (p in packets) {
                val n = try { dec.decode(p, 0, p.size, buf, 0, 5760, false) } catch (e: Throwable) { -1 }
                if (n <= 0) errors++ else for (i in 0 until n) pcm.add(buf[i])
            }
            val s = pcm.toShortArray()
            val r1 = toneRatio(s, rate, 1000.0)
            val r2 = toneRatio(s, rate, 2000.0)
            out.append("%5d Hz %-26s errors=%4d/%d  1kHz=%7.1f  2kHz=%7.1f\n".format(rate, name, errors, packets.size, r1, r2))
            if (rate == 16000 && name.startsWith("A")) File(f.parentFile, f.nameWithoutExtension + "-A.raw").writeBytes(toBytes(s))
        }
        File(f.parentFile, f.nameWithoutExtension + "-probe.txt").writeText(out.toString())
        println(out)
    }

    /** Best, over 20 ms frames, of tone energy vs the mean of off-tone bins. ~1 = noise. */
    private fun toneRatio(s: ShortArray, rate: Int, hz: Double): Double {
        val n = rate / 50
        var best = 0.0
        var i = 0
        while (i + n <= s.size) {
            val on = goertzel(s, i, n, rate, hz)
            val offs = listOf(0.63, 0.77, 1.31, 1.47).map { goertzel(s, i, n, rate, hz * it) }
            val off = offs.average().coerceAtLeast(1.0)
            best = maxOf(best, on / off)
            i += n
        }
        return best
    }

    private fun goertzel(s: ShortArray, off: Int, n: Int, rate: Int, hz: Double): Double {
        val w = 2 * Math.PI * hz / rate
        val c = 2 * Math.cos(w)
        var a = 0.0; var b = 0.0
        for (k in 0 until n) { val v = s[off + k] + c * a - b; b = a; a = v }
        return a * a + b * b - c * a * b
    }

    private fun toBytes(s: ShortArray) = ByteArray(s.size * 2) { k -> (if (k % 2 == 0) s[k / 2].toInt() else s[k / 2].toInt() shr 8).toByte() }
}

/**
 * Converts recorder .opus files to standard WAV using the framing found by ToneProbe:
 * each 80-byte slot is 'K', flags, pad, then an Opus SILK-WB 20 ms packet minus its TOC
 * byte (0x48). Run with -Dprobe.decode=/path/a.opus,/path/b.opus → writes a.wav, b.wav.
 */
class DecodeToWav {
    @Test fun decode() {
        val list = (System.getProperty("probe.decode") ?: "").split(',').map { File(it.trim()) }.filter { it.isFile }
        assumeTrue("set -Dprobe.decode to run", list.isNotEmpty())
        for (f in list) {
            val dec = OpusDecoder(16000, 1)
            val buf = ShortArray(5760)
            val pcm = java.io.ByteArrayOutputStream()
            var errors = 0; var slots = 0
            for (s in f.readBytes().toList().chunked(80).map { it.toByteArray() }.filter { it.size == 80 }) {
                slots++
                val hasPad = (s[1].toInt() and 0x40) != 0
                val body = if (hasPad) s.copyOfRange(3, (3 + 77 - (s[2].toInt() and 0xFF)).coerceIn(3, 80)) else s.copyOfRange(2, 80)
                val p = byteArrayOf(0x48) + body
                val n = try { dec.decode(p, 0, p.size, buf, 0, 5760, false) } catch (e: Throwable) { -1 }
                if (n <= 0) { errors++; repeat(640) { pcm.write(0) } }
                else for (i in 0 until n) { pcm.write(buf[i].toInt() and 0xFF); pcm.write(buf[i].toInt() shr 8 and 0xFF) }
            }
            val data = pcm.toByteArray()
            val hdr = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()); putInt(36 + data.size); put("WAVE".toByteArray())
                put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(16000); putInt(32000)
                putShort(2); putShort(16); put("data".toByteArray()); putInt(data.size)
            }.array()
            val out = File(f.parentFile, f.nameWithoutExtension + ".wav")
            out.writeBytes(hdr + data)
            println("${f.name}: $slots slots, $errors errors → ${out.name} (${data.size / 32000.0} s)")
        }
    }
}
