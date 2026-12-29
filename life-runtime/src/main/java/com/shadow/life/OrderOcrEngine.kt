package com.shadow.life

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import android.graphics.Rect
import androidx.core.graphics.scale
import java.io.InputStream
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.*

/** CPU only. Own both sessions for one crop, never for the lifetime of the service. */
internal object OrderOcrEngine {
    private const val MAX_LINES = 16
    private const val HEIGHT = 48

    suspend fun read(crop: Bitmap, open: (String) -> InputStream): List<OrderOcrLine> =
        withContext(Dispatchers.Default) {
            val env = OrtEnvironment.getEnvironment()
            fun session(name: String, threads: Int) = OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(threads)
                options.setInterOpNumThreads(1)
                options.addConfigEntry("session.intra_op.allow_spinning", "0")
                env.createSession(open(name).use { it.readBytes() }, options)
            }
            val boxes = session("det.onnx", 4).use { detect(env, it, crop) }
            if (boxes.size !in 3..MAX_LINES) return@withContext emptyList()
            ensureActive()
            val vocab = open("vocab.txt").bufferedReader().use { it.readLines() }.toMutableList()
            require(vocab.size == 18708)
            vocab.add(0, "") // CTC blank
            vocab.add(" ")
            session("rec.onnx", 1).use { recognizer ->
                val lines = mutableListOf<OrderOcrLine>()
                for (batch in boxes.chunked(4)) {
                    // Wait for sibling reads before closing the shared ONNX session, even on cancellation.
                    lines += coroutineScope {
                        batch.map { region ->
                            async {
                                val normal = region.bounds(1.5f)
                                val line = recognize(env, recognizer, vocab, crop, normal)
                                val currency = retryCurrency(line.text)
                                if (currency || retryQuantity(line)) {
                                    val tight = recognize(env, recognizer, vocab, crop, region.bounds(1.1f))
                                    if (currency) verifiedCurrency(line, tight) else verifiedQuantity(line, tight)
                                } else line
                            }
                        }.awaitAll()
                    }
                }
                lines
            }
        }

    private fun input(env: OrtEnvironment, bitmap: Bitmap, w: Int, h: Int, stride: Int, detect: Boolean): OnnxTensor {
        val scaled = bitmap.scale(w, h, true)
        val pixels = IntArray(w * h)
        try { scaled.getPixels(pixels, 0, w, 0, 0, w, h) }
        finally { if (scaled !== bitmap) scaled.recycle() }
        val plane = stride * h
        val data = FloatArray(plane * 3)
        for (i in pixels.indices) {
            val j = if (w == stride) i else i / w * stride + i % w
            val p = pixels[i]
            val b = (p and 255) / 255f
            val g = (p shr 8 and 255) / 255f
            val r = (p shr 16 and 255) / 255f
            data[j] = if (detect) (b - .485f) / .229f else b * 2 - 1
            data[plane + j] = if (detect) (g - .456f) / .224f else g * 2 - 1
            data[plane * 2 + j] = if (detect) (r - .406f) / .225f else r * 2 - 1
        }
        return OnnxTensor.createTensor(env, FloatBuffer.wrap(data), longArrayOf(1, 3, h.toLong(), stride.toLong()))
    }

    private class Region(val rect: Rect, val w: Int, val h: Int, val width: Int, val height: Int) {
        fun bounds(margin: Float): Rect {
            val dx = margin * rect.width() * rect.height() / (2 * (rect.width() + rect.height()))
            return Rect(
                ((rect.left - dx) * width / w).roundToInt().coerceAtLeast(0),
                ((rect.top - dx) * height / h).roundToInt().coerceAtLeast(0),
                ((rect.right + dx) * width / w).roundToInt().coerceAtMost(width),
                ((rect.bottom + dx) * height / h).roundToInt().coerceAtMost(height)
            )
        }
    }

    // Horizontal order rows only. Find 4-connected components in the probability map.
    private fun detect(env: OrtEnvironment, model: OrtSession, crop: Bitmap): List<Region> {
        val scale = minOf(1.0, 1280.0 / maxOf(crop.width, crop.height))
        fun aligned(n: Int) = (n * scale / 32).roundToInt().coerceAtLeast(1) * 32
        val w = aligned(crop.width)
        val h = aligned(crop.height)
        val map = FloatArray(w * h)
        input(env, crop, w, h, w, true).use { tensor ->
            model.run(mapOf("x" to tensor)).use { (it[0] as OnnxTensor).floatBuffer.get(map) }
        }
        val regions = mutableListOf<Region>()
        val queue = IntArray(map.size)
        val steps = intArrayOf(-w, -1, 1, w)
        for (start in map.indices) {
            if (map[start] < .30f) continue
            var count = 1
            var head = 0
            queue[0] = start
            var sum = map[start]
            map[start] = -1f
            var left = w
            var top = h
            var right = 0
            var bottom = 0
            while (head < count) {
                val i = queue[head++]
                val x = i % w
                val y = i / w
                left = minOf(left, x)
                top = minOf(top, y)
                right = maxOf(right, x)
                bottom = maxOf(bottom, y)
                for (step in steps) {
                    if (step == -1 && x == 0 || step == 1 && x == w - 1) continue
                    val j = i + step
                    if (j !in map.indices || map[j] < .30f) continue
                    sum += map[j]
                    map[j] = -1f
                    queue[count++] = j
                }
            }
            val rect = Rect(left, top, right + 1, bottom + 1)
            if (rect.width() < 3 || rect.height() < 3 || sum / (rect.width() * rect.height()) < .43f) continue
            if (regions.size == MAX_LINES) return emptyList()
            regions += Region(rect, w, h, crop.width, crop.height)
        }
        return regions
    }

    private fun recognize(env: OrtEnvironment, model: OrtSession, vocab: List<String>, crop: Bitmap, rect: Rect): OrderOcrLine {
        val width = ceil(rect.width() * HEIGHT.toDouble() / rect.height()).toInt().coerceIn(8, 1408)
        val stride = maxOf(64, (width + 7) / 8 * 8)
        val line = Bitmap.createBitmap(crop, rect.left, rect.top, rect.width(), rect.height())
        val tensor = try { input(env, line, width, HEIGHT, stride, false) }
                     finally { if (line !== crop) line.recycle() }
        var last = -1
        var count = 0
        var score = 0f
        val text = StringBuilder()
        tensor.use {
            model.run(mapOf("x" to it)).use { result ->
                val ids = (result[0] as OnnxTensor).longBuffer
                val scores = (result[1] as OnnxTensor).floatBuffer
                while (ids.hasRemaining()) {
                    val id = ids.get().toInt()
                    val probability = scores.get()
                    if (id != 0 && id != last) {
                        text.append(vocab[id])
                        score += probability
                        count++
                    }
                    last = id
                }
            }
        }
        return OrderOcrLine(rect.left, rect.top, rect.width(), rect.height(), text.toString().trim(), score / maxOf(1, count))
    }
}
