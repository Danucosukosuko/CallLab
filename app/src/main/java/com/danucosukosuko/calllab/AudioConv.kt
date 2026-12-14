package com.danucosukosuko.calllab

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Convierte cualquier audio que Android sepa leer (mp3, m4a, ogg, wav…) a WAV
 * PCM 16 bits mono 16 kHz, que es lo que mejor se lleva el reproductor de llamadas.
 * Se procesa por trozos para no llenar la memoria con audios largos.
 */
object AudioConv {
    const val RATE = 16000

    fun convert(ctx: Context, uri: Uri, out: File) = run(out) { it.setDataSource(ctx, uri, null) }
    fun convert(input: File, out: File) = run(out) { it.setDataSource(input.absolutePath) }

    private fun run(out: File, source: (MediaExtractor) -> Unit) {
        val ex = MediaExtractor()
        try {
            source(ex)
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IllegalArgumentException("El archivo no tiene audio")
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(fmt, null, null, 0)
            codec.start()

            var inRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val writer = WavWriter(out, RATE)
            val res = Resampler()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            try {
                while (!outputDone) {
                    if (!inputDone) {
                        val ii = codec.dequeueInputBuffer(10_000)
                        if (ii >= 0) {
                            val buf = codec.getInputBuffer(ii)!!
                            val n = ex.readSampleData(buf, 0)
                            if (n < 0) {
                                codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0)
                                ex.advance()
                            }
                        }
                    }
                    val oi = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val of = codec.outputFormat
                            inRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                        oi >= 0 -> {
                            val buf = codec.getOutputBuffer(oi)!!
                            buf.position(info.offset); buf.limit(info.offset + info.size)
                            val sb = buf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            val frames = sb.remaining() / channels
                            val mono = ShortArray(frames)
                            for (f in 0 until frames) {
                                var acc = 0
                                for (c in 0 until channels) acc += sb.get(f * channels + c)
                                mono[f] = (acc / channels).toShort()
                            }
                            writer.write(res.process(mono, inRate, RATE))
                            codec.releaseOutputBuffer(oi, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        }
                    }
                }
            } finally {
                codec.stop(); codec.release()
                writer.close()
            }
        } finally {
            ex.release()
        }
    }

    /** Remuestreo lineal en streaming (guarda la posición entre trozos). */
    private class Resampler {
        private var pos = 0.0
        private var last: Short = 0
        fun process(input: ShortArray, from: Int, to: Int): ShortArray {
            if (from == to) return input
            val step = from.toDouble() / to
            val out = ArrayList<Short>((input.size * to / from) + 2)
            // posición relativa: -1 = muestra anterior guardada
            while (pos < input.size) {
                val i = pos.toInt()
                val frac = pos - i
                val a = if (i - 1 < 0) last.toInt() else input[i - 1].toInt()
                val b = input[i].toInt()
                out.add((a + (b - a) * frac).toInt().toShort())
                pos += step
            }
            pos -= input.size
            if (input.isNotEmpty()) last = input[input.size - 1]
            return out.toShortArray()
        }
    }

    private class WavWriter(private val file: File, private val rate: Int) {
        private val os = BufferedOutputStream(FileOutputStream(file))
        private var bytes = 0L
        init { os.write(ByteArray(44)) }
        fun write(s: ShortArray) {
            val bb = ByteBuffer.allocate(s.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            bb.asShortBuffer().put(s)
            os.write(bb.array()); bytes += s.size * 2
        }
        fun close() {
            os.close()
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()); h.putInt((36 + bytes).toInt()); h.put("WAVE".toByteArray())
            h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(1)
            h.putInt(rate); h.putInt(rate * 2); h.putShort(2); h.putShort(16)
            h.put("data".toByteArray()); h.putInt(bytes.toInt())
            RandomAccessFile(file, "rw").use { it.seek(0); it.write(h.array()) }
        }
    }
}
