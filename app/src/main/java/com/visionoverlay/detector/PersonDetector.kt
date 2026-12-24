package com.visionoverlay.detector

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Inferência local de visão computacional, sem qualquer chamada de rede.
 *
 * Usa um modelo SSD MobileNet V1 quantizado (uint8), treinado no dataset
 * público COCO (80 categorias de objetos comuns: pessoa, cadeira, carro,
 * animal, etc.). Este wrapper filtra deliberadamente a saída do modelo para
 * manter somente a classe "person" — nenhuma outra categoria é reportada ou
 * desenhada.
 *
 * O arquivo do modelo (assets/detect.tflite) e o mapa de rótulos
 * (assets/labelmap.txt) NÃO estão incluídos no código-fonte: eles são
 * baixados automaticamente pelo workflow do GitHub Actions a partir do
 * repositório oficial de modelos do TensorFlow, antes da compilação do APK.
 * Veja o README para a URL exata e instruções de substituição do modelo.
 */
class PersonDetector(context: Context) {

    data class Detection(
        /** Caixa delimitadora normalizada (0..1) em relação ao frame de entrada. */
        val box: RectF,
        val score: Float
    )

    private val interpreter: Interpreter
    private val labels: List<String>

    init {
        val modelBuffer = loadModelFile(context, MODEL_FILE)
            ?: throw IllegalStateException(
                "Modelo ausente em assets/$MODEL_FILE. Compile o APK através do " +
                    "workflow do GitHub Actions, que baixa o modelo antes do build."
            )
        val options = Interpreter.Options().apply {
            setNumThreads(4)
        }
        interpreter = Interpreter(modelBuffer, options)
        labels = loadLabels(context, LABELS_FILE)
    }

    /**
     * Executa a inferência sobre um bitmap já recortado/redimensionado pelo
     * chamador. Retorna somente detecções da classe "person" acima do score
     * mínimo configurado.
     */
    fun detectPersons(bitmap: Bitmap): List<Detection> {
        val resized = if (bitmap.width == INPUT_SIZE && bitmap.height == INPUT_SIZE) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, INPUT_SIZE, INPUT_SIZE, true)
        }

        val inputBuffer = bitmapToByteBuffer(resized)
        if (resized !== bitmap) {
            resized.recycle()
        }

        val outputLocations = Array(1) { Array(MAX_DETECTIONS) { FloatArray(4) } }
        val outputClasses = Array(1) { FloatArray(MAX_DETECTIONS) }
        val outputScores = Array(1) { FloatArray(MAX_DETECTIONS) }
        val numDetections = FloatArray(1)

        val outputs = mapOf(
            0 to outputLocations,
            1 to outputClasses,
            2 to outputScores,
            3 to numDetections
        )

        interpreter.runForMultipleInputsOutputs(arrayOf<Any>(inputBuffer), outputs)

        val detectionCount = numDetections[0].toInt().coerceIn(0, MAX_DETECTIONS)
        val results = mutableListOf<Detection>()

        for (i in 0 until detectionCount) {
            val score = outputScores[0][i]
            if (score < MIN_SCORE) continue

            val classId = outputClasses[0][i].toInt()
            // O labelmap oficial deste modelo começa com "???" na posição 0,
            // então o rótulo real fica deslocado em +1.
            val label = labels.getOrNull(classId + 1) ?: continue
            if (label != "person") continue

            val top = outputLocations[0][i][0].coerceIn(0f, 1f)
            val left = outputLocations[0][i][1].coerceIn(0f, 1f)
            val bottom = outputLocations[0][i][2].coerceIn(0f, 1f)
            val right = outputLocations[0][i][3].coerceIn(0f, 1f)

            if (right <= left || bottom <= top) continue

            results.add(Detection(RectF(left, top, right, bottom), score))
        }

        return results
    }

    fun close() {
        interpreter.close()
    }

    private fun bitmapToByteBuffer(bitmap: Bitmap): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(INPUT_SIZE * INPUT_SIZE * 3)
        buffer.order(ByteOrder.nativeOrder())

        val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
        bitmap.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)

        for (pixel in pixels) {
            buffer.put(((pixel shr 16) and 0xFF).toByte()) // R
            buffer.put(((pixel shr 8) and 0xFF).toByte())  // G
            buffer.put((pixel and 0xFF).toByte())          // B
        }
        buffer.rewind()
        return buffer
    }

    private fun loadModelFile(context: Context, fileName: String): ByteBuffer? {
        return try {
            val assetFileDescriptor = context.assets.openFd(fileName)
            FileInputStream(assetFileDescriptor.fileDescriptor).use { inputStream ->
                val fileChannel = inputStream.channel
                val startOffset = assetFileDescriptor.startOffset
                val declaredLength = assetFileDescriptor.declaredLength
                fileChannel.map(FileChannel.MapMode.READ_ONLY, startOffset, declaredLength)
            }
        } catch (e: IOException) {
            null
        }
    }

    private fun loadLabels(context: Context, fileName: String): List<String> {
        return try {
            context.assets.open(fileName).bufferedReader().readLines()
        } catch (e: IOException) {
            emptyList()
        }
    }

    companion object {
        const val MODEL_FILE = "detect.tflite"
        const val LABELS_FILE = "labelmap.txt"
        const val INPUT_SIZE = 300
        private const val MAX_DETECTIONS = 10
        private const val MIN_SCORE = 0.55f

        /** Verifica se o modelo está presente nos assets antes de instanciar o detector. */
        fun isModelAvailable(context: Context): Boolean {
            return try {
                context.assets.open(MODEL_FILE).close()
                true
            } catch (e: IOException) {
                false
            }
        }
    }
}
