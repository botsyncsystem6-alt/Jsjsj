package com.visionoverlay.detector

import java.nio.FloatBuffer
import kotlin.math.exp
import kotlin.math.roundToInt

/** Tamanho da entrada e decodificação da saída do YOLOX. */
object Yolox {
    /** Baixo de propósito: notas fracas só servem para manter quem já está marcado. */
    const val MIN_SCORE = 0.2f
    private const val VALUES = 85
    private val STRIDES = intArrayOf(8, 16, 32)

    /** Entrada com a mesma proporção da tela (sem tarjas), em múltiplos de 32. */
    data class Shape(val width: Int, val height: Int, val scale: Float) {
        val anchors get() = STRIDES.sumOf { (width / it) * (height / it) }
    }

    fun shape(frameW: Int, frameH: Int, longSide: Int): Shape {
        val scale = longSide / maxOf(frameW, frameH).toFloat()
        fun up(v: Float) = (v.roundToInt() + 31) / 32 * 32
        return Shape(up(frameW * scale), up(frameH * scale), scale)
    }

    /** [out]: [anchors, 85] = x, y, w, h, objectness, 80 classes. Retorna caixas 0..1. */
    fun decode(out: FloatBuffer, shape: Shape, frameW: Int, frameH: Int): List<Detection> {
        val r = shape.scale
        val found = ArrayList<Detection>()
        var row = 0
        for (stride in STRIDES) {
            for (gy in 0 until shape.height / stride) for (gx in 0 until shape.width / stride) {
                val o = row++ * VALUES
                val person = out.get(o + 5) // classe 0 = pessoa
                val score = out.get(o + 4) * person
                if (score < MIN_SCORE) continue
                if ((6 until VALUES).any { out.get(o + it) > person }) continue

                val cx = (out.get(o) + gx) * stride / r
                val cy = (out.get(o + 1) + gy) * stride / r
                val w = exp(out.get(o + 2)) * stride / r
                val h = exp(out.get(o + 3)) * stride / r
                val left = (cx - w / 2).coerceIn(0f, frameW.toFloat())
                val top = (cy - h / 2).coerceIn(0f, frameH.toFloat())
                val right = (cx + w / 2).coerceIn(0f, frameW.toFloat())
                val bottom = (cy + h / 2).coerceIn(0f, frameH.toFloat())
                if (right - left < 4f || bottom - top < 8f) continue
                found.add(
                    Detection(Box(left / frameW, top / frameH, right / frameW, bottom / frameH), score)
                )
            }
        }
        return nms(found)
    }

    fun nms(all: List<Detection>): List<Detection> {
        val kept = ArrayList<Detection>()
        for (d in all.sortedByDescending { it.score }) {
            val i = kept.indexOfFirst { it.box.samePerson(d.box) }
            if (i < 0) {
                kept.add(d)
            } else if (d.box.area > kept[i].box.area * 1.3f && d.score > kept[i].score * 0.6f) {
                // Ficou só o pedaço? Troca pela caixa do corpo inteiro.
                kept[i] = Detection(d.box, kept[i].score)
            }
        }
        return kept
    }
}
