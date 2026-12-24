package com.visionoverlay.detector

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Detector local (sem rede) com YOLOX (Apache 2.0), somente a classe "pessoa".
 * Deve ser usado por uma única thread.
 */
class PersonDetector(context: Context, model: String) {

    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = env.createSession(
        context.assets.open(model).use { it.readBytes() },
        OrtSession.SessionOptions().apply { setIntraOpNumThreads(4) }
    )
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** Memória reaproveitada entre análises; refeita só se a tela girar. */
    private class Buffers(val shape: Yolox.Shape) {
        val input: Bitmap = Bitmap.createBitmap(shape.width, shape.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(input)
        val pixels = IntArray(shape.width * shape.height)
        val values = FloatArray(pixels.size * 3)
        val buffer: FloatBuffer = ByteBuffer.allocateDirect(values.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
    }

    /** Um conjunto por tamanho de entrada (passada rápida e completa). */
    private val cache = HashMap<Yolox.Shape, Buffers>()

    private fun buffersFor(shape: Yolox.Shape): Buffers {
        cache[shape]?.let { return it }
        // Girar a tela muda os tamanhos: descarta os antigos.
        if (cache.size >= 4) release()
        return Buffers(shape).also { cache[shape] = it }
    }

    private fun release() {
        cache.values.forEach { it.input.recycle() }
        cache.clear()
    }

    /** A primeira análise de cada tamanho é bem mais lenta; faz isso antes de começar. */
    fun warmUp(width: Int, height: Int, vararg sides: Int) {
        val blank = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        for (side in sides) detect(blank, width, height, side)
        blank.recycle()
    }

    /**
     * [width] x [height] é a área útil do bitmap (pode haver preenchimento à direita).
     * Retorna caixas normalizadas (0..1) dessa área.
     */
    fun detect(bitmap: Bitmap, width: Int, height: Int, longSide: Int): List<Detection> {
        val shape = Yolox.shape(width, height, longSide)
        val b = buffersFor(shape)

        b.canvas.drawColor(Color.rgb(114, 114, 114))
        b.canvas.drawBitmap(
            bitmap,
            Rect(0, 0, width, height),
            RectF(0f, 0f, width * shape.scale, height * shape.scale),
            paint
        )
        b.input.getPixels(b.pixels, 0, shape.width, 0, 0, shape.width, shape.height)
        val n = b.pixels.size
        for (i in 0 until n) {
            val p = b.pixels[i]
            b.values[i] = (p and 0xFF).toFloat()                  // B
            b.values[n + i] = ((p shr 8) and 0xFF).toFloat()      // G
            b.values[2 * n + i] = ((p shr 16) and 0xFF).toFloat() // R
        }
        b.buffer.clear()
        b.buffer.put(b.values)
        b.buffer.rewind()

        val dims = longArrayOf(1, 3, shape.height.toLong(), shape.width.toLong())
        OnnxTensor.createTensor(env, b.buffer, dims).use { tensor ->
            session.run(mapOf("images" to tensor)).use { result ->
                val out = (result.get(0) as OnnxTensor).floatBuffer
                return Yolox.decode(out, shape, width, height)
            }
        }
    }

    fun close() {
        session.close()
        release()
    }

    companion object {
        const val FAST_MODEL = "yolox_nano.onnx"
        const val PRECISE_MODEL = "yolox_tiny.onnx"

        fun isModelAvailable(context: Context): Boolean {
            val assets = context.assets.list("") ?: return false
            return FAST_MODEL in assets && PRECISE_MODEL in assets
        }
    }
}
