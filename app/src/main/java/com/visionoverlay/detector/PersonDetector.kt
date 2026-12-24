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

/**
 * Detector local (sem rede) com YOLOX-Tiny (Apache 2.0), somente a classe "pessoa".
 * A proporção da imagem é preservada (letterbox), para as caixas saírem no tamanho certo.
 * Deve ser usado por uma única thread.
 */
class PersonDetector(context: Context) {

    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = env.createSession(
        context.assets.open(MODEL_FILE).use { it.readBytes() },
        OrtSession.SessionOptions().apply { setIntraOpNumThreads(4) }
    )

    private val size = Yolox.INPUT
    private val input = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(input)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val pixels = IntArray(size * size)
    private val values = FloatArray(3 * size * size)
    private val buffer = ByteBuffer.allocateDirect(values.size * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()

    /**
     * [width] x [height] é a área útil do bitmap (pode haver preenchimento à direita).
     * Retorna caixas normalizadas (0..1) dessa área.
     */
    fun detect(bitmap: Bitmap, width: Int, height: Int, mode: Int): List<Detection> {
        val found = ArrayList<Detection>()
        Yolox.tiles(width, height, mode).forEachIndexed { index, tile ->
            prepare(bitmap, tile)
            OnnxTensor.createTensor(env, buffer, longArrayOf(1, 3, size.toLong(), size.toLong())).use { tensor ->
                session.run(mapOf("images" to tensor)).use { result ->
                    val out = (result.get(0) as OnnxTensor).floatBuffer
                    found.addAll(Yolox.decode(out, tile, index, width, height))
                }
            }
        }
        return Yolox.merge(found).map {
            val b = it.box
            it.copy(box = Box(b.left / width, b.top / height, b.right / width, b.bottom / height))
        }
    }

    private fun prepare(source: Bitmap, tile: Yolox.Tile) {
        val r = Yolox.scale(tile)
        canvas.drawColor(Color.rgb(114, 114, 114))
        canvas.drawBitmap(
            source,
            Rect(tile.x, tile.y, tile.x + tile.w, tile.y + tile.h),
            RectF(0f, 0f, tile.w * r, tile.h * r),
            paint
        )
        input.getPixels(pixels, 0, size, 0, 0, size, size)
        val n = size * size
        for (i in 0 until n) {
            val p = pixels[i]
            values[i] = (p and 0xFF).toFloat()                 // B
            values[n + i] = ((p shr 8) and 0xFF).toFloat()     // G
            values[2 * n + i] = ((p shr 16) and 0xFF).toFloat() // R
        }
        buffer.clear()
        buffer.put(values)
        buffer.rewind()
    }

    fun close() {
        session.close()
        input.recycle()
    }

    companion object {
        const val MODEL_FILE = "yolox_tiny.onnx"

        fun isModelAvailable(context: Context): Boolean =
            context.assets.list("")?.contains(MODEL_FILE) == true
    }
}
