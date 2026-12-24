package com.visionoverlay.detector

import java.nio.FloatBuffer
import kotlin.math.exp

/** Divisão em blocos, decodificação da saída do YOLOX e união dos resultados. */
object Yolox {
    const val INPUT = 416
    const val MIN_SCORE = 0.25f
    private const val VALUES = 85
    private val STRIDES = intArrayOf(8, 16, 32)

    data class Tile(val x: Int, val y: Int, val w: Int, val h: Int)

    /**
     * Telas alongadas são divididas em dois blocos sobrepostos: cada pessoa chega
     * ao modelo com quase o dobro da resolução.
     */
    fun tiles(width: Int, height: Int, mode: Int): List<Tile> {
        val full = Tile(0, 0, width, height)
        val long = maxOf(width, height)
        if (mode == 0 || long < minOf(width, height) * 1.5f) return listOf(full)
        val len = (long * 0.55f).toInt()
        val split = if (height >= width) {
            listOf(Tile(0, 0, width, len), Tile(0, height - len, width, len))
        } else {
            listOf(Tile(0, 0, len, height), Tile(width - len, 0, len, height))
        }
        return if (mode >= 2) split + full else split
    }

    fun scale(tile: Tile): Float = minOf(INPUT / tile.w.toFloat(), INPUT / tile.h.toFloat())

    /** [out] tem formato [3549, 85]: x, y, w, h, objectness, 80 classes. */
    fun decode(out: FloatBuffer, tile: Tile, tileIndex: Int, frameW: Int, frameH: Int): List<Detection> {
        val r = scale(tile)
        val result = ArrayList<Detection>()
        var row = 0
        for (stride in STRIDES) {
            val n = INPUT / stride
            for (gy in 0 until n) for (gx in 0 until n) {
                val o = row++ * VALUES
                val score = out.get(o + 4) * out.get(o + 5) // classe 0 = pessoa
                if (score < MIN_SCORE) continue
                // Só aceita se "pessoa" for a classe mais provável desta posição.
                val person = out.get(o + 5)
                if ((6 until VALUES).any { out.get(o + it) > person }) continue

                val cx = (out.get(o) + gx) * stride / r
                val cy = (out.get(o + 1) + gy) * stride / r
                val w = exp(out.get(o + 2)) * stride / r
                val h = exp(out.get(o + 3)) * stride / r
                val l = (cx - w / 2).coerceIn(0f, tile.w.toFloat())
                val t = (cy - h / 2).coerceIn(0f, tile.h.toFloat())
                val rr = (cx + w / 2).coerceIn(0f, tile.w.toFloat())
                val b = (cy + h / 2).coerceIn(0f, tile.h.toFloat())
                if (rr - l < 4f || b - t < 8f) continue

                val m = 3f
                val cut = (tile.x > 0 && l < m) || (tile.y > 0 && t < m) ||
                    (tile.x + tile.w < frameW && rr > tile.w - m) ||
                    (tile.y + tile.h < frameH && b > tile.h - m)
                result.add(Detection(Box(l + tile.x, t + tile.y, rr + tile.x, b + tile.y), score, tileIndex, cut))
            }
        }
        return result
    }

    /** NMS + junção de pessoas cortadas na divisa entre dois blocos. */
    fun merge(all: List<Detection>): List<Detection> {
        // Caixas inteiras têm prioridade sobre caixas cortadas.
        val sorted = all.sortedWith(compareBy<Detection> { it.cut }.thenByDescending { it.score })
        val kept = ArrayList<Detection>()
        for (d in sorted) {
            var drop = false
            for (i in kept.indices) {
                val k = kept[i]
                if (d.box.iou(k.box) > 0.5f) { drop = true; break }
                if (d.tile == k.tile) continue
                // Pedaço de uma pessoa que outro bloco já viu inteira.
                if (d.cut && d.box.intersection(k.box) > 0.7f * d.box.area) { drop = true; break }
                // Duas metades da mesma pessoa.
                if (d.cut && k.cut && sameSplitPerson(d.box, k.box)) {
                    kept[i] = k.copy(box = k.box.union(d.box), score = maxOf(k.score, d.score))
                    drop = true
                    break
                }
            }
            if (!drop) kept.add(d)
        }
        return kept
    }

    private fun sameSplitPerson(a: Box, b: Box): Boolean {
        if (a.intersection(b) <= 0f) return false
        val ox = minOf(a.right, b.right) - maxOf(a.left, b.left)
        val oy = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
        return ox > 0.7f * minOf(a.width, b.width) || oy > 0.7f * minOf(a.height, b.height)
    }
}
