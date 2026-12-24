package com.visionoverlay.detector

import android.graphics.RectF

/**
 * Rastreamento temporal simples e suavização de coordenadas.
 *
 * Objetivo: dado um novo conjunto de detecções por frame, associá-las às
 * detecções do frame anterior (por sobreposição/IoU) e aplicar uma média
 * móvel exponencial (EMA) sobre as coordenadas, para reduzir tremedeira.
 *
 * Trilhas (tracks) não vistas por mais de [maxMissedFrames] são descartadas,
 * o que evita caixas "fantasmas" persistindo na tela.
 */
class Tracker(
    private val smoothingFactor: Float = 0.45f,
    private val maxMissedFrames: Int = 5,
    private val iouThreshold: Float = 0.3f
) {

    data class Track(
        val id: Int,
        var box: RectF,
        var score: Float,
        var missedFrames: Int = 0
    )

    private val tracks = mutableListOf<Track>()
    private var nextId = 0

    /**
     * Atualiza as trilhas com as detecções do frame atual e retorna o
     * conjunto de trilhas já suavizadas para desenho.
     */
    @Synchronized
    fun update(detections: List<PersonDetector.Detection>): List<Track> {
        val unmatched = detections.toMutableList()

        for (track in tracks) {
            var best: PersonDetector.Detection? = null
            var bestIoU = iouThreshold
            for (det in unmatched) {
                val overlap = iou(track.box, det.box)
                if (overlap > bestIoU) {
                    bestIoU = overlap
                    best = det
                }
            }
            if (best != null) {
                track.box = smoothed(track.box, best.box)
                track.score = best.score
                track.missedFrames = 0
                unmatched.remove(best)
            } else {
                track.missedFrames += 1
            }
        }

        tracks.removeAll { it.missedFrames > maxMissedFrames }

        for (det in unmatched) {
            tracks.add(Track(id = nextId++, box = det.box, score = det.score))
        }

        return tracks.map { it.copy(box = RectF(it.box)) }
    }

    @Synchronized
    fun reset() {
        tracks.clear()
    }

    private fun smoothed(previous: RectF, current: RectF): RectF {
        val factor = smoothingFactor
        return RectF(
            lerp(previous.left, current.left, factor),
            lerp(previous.top, current.top, factor),
            lerp(previous.right, current.right, factor),
            lerp(previous.bottom, current.bottom, factor)
        )
    }

    private fun lerp(a: Float, b: Float, factor: Float): Float = a + (b - a) * factor

    private fun iou(a: RectF, b: RectF): Float {
        val left = maxOf(a.left, b.left)
        val top = maxOf(a.top, b.top)
        val right = minOf(a.right, b.right)
        val bottom = minOf(a.bottom, b.bottom)
        if (right <= left || bottom <= top) return 0f

        val intersection = (right - left) * (bottom - top)
        val areaA = (a.right - a.left) * (a.bottom - a.top)
        val areaB = (b.right - b.left) * (b.bottom - b.top)
        val union = areaA + areaB - intersection
        return if (union <= 0f) 0f else intersection / union
    }
}
