package com.visionoverlay.detector

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Guarda as pessoas marcadas. [follow] move as caixas a cada frame (barato);
 * [update] corrige com o resultado da IA (mais lento).
 * Deve ser usado por uma única thread.
 */
class Tracker {

    data class Track(
        val id: Int,
        val box: Box,
        val score: Float,
        val confirmed: Boolean,
        /** Análises seguidas sem encontrar a pessoa. */
        val misses: Int = 0,
        /** O conteúdo da caixa mudou de repente (corte de cena, pessoa sumiu). */
        val suspect: Boolean = false
    )

    private var tracks = ArrayList<Track>()
    private var nextId = 0

    val visible: List<Track> get() = tracks.filter { it.confirmed }

    fun follow(prev: GrayFrame, cur: GrayFrame, screen: Motion.Shift) {
        val next = ArrayList<Track>()
        for (t in tracks) {
            val m = Motion.box(prev, cur, t.box, screen, 8)
            val use = if (m.ok) m else screen
            val box = t.box.shifted(use.dx / cur.width, use.dy / cur.height)
            if (box.cx !in 0f..1f || box.cy !in 0f..1f) continue
            next.add(t.copy(box = box, suspect = t.suspect || !m.ok))
        }
        tracks = next
    }

    /** [detections] já na posição do frame atual. */
    fun update(detections: List<Detection>) {
        class Match(val t: Int, val d: Int, val quality: Float)

        val matches = ArrayList<Match>()
        for (t in tracks.indices) for (d in detections.indices) {
            val a = tracks[t].box
            val b = detections[d].box
            val iou = a.iou(b)
            val similar = b.height < a.height * 1.6f && a.height < b.height * 1.6f
            val near = similar && hypot(a.cx - b.cx, a.cy - b.cy) < a.width * 0.8f
            if (iou > 0.25f || near) matches.add(Match(t, d, iou + if (near) 0.1f else 0f))
        }
        matches.sortByDescending { it.quality }

        val chosen = HashMap<Int, Int>()
        val used = HashSet<Int>()
        for (m in matches) {
            if (m.t !in chosen && m.d !in used) {
                chosen[m.t] = m.d
                used.add(m.d)
            }
        }

        val next = ArrayList<Track>()
        for (t in tracks.indices) {
            val old = tracks[t]
            val d = chosen[t]
            if (d != null) {
                val det = detections[d]
                val size = maxOf(old.box.height, 0.01f)
                val diff = maxOf(
                    hypot(det.box.cx - old.box.cx, det.box.cy - old.box.cy),
                    abs(det.box.height - old.box.height)
                ) / size
                // Parada = firme; diferente = vai direto para o lugar certo.
                val box = old.box.lerp(det.box, (0.5f + 5f * diff).coerceAtMost(1f))
                next.add(Track(old.id, box, det.score, confirmed = true))
            } else if (old.confirmed && !old.suspect && old.misses < 1) {
                next.add(old.copy(misses = old.misses + 1))
            }
        }
        for (d in detections.indices) {
            val det = detections[d]
            if (d in used || det.score < NEW_SCORE) continue
            if (next.any { it.box.iou(det.box) > 0.5f }) continue
            next.add(Track(nextId++, det.box, det.score, confirmed = det.score >= SURE_SCORE))
        }
        tracks = next
    }

    /** Há algo pendente: vale rodar a IA de novo mesmo com a tela parada. */
    fun needsAnotherPass(): Boolean = tracks.any { !it.confirmed || it.misses > 0 }

    fun reset() = tracks.clear()

    companion object {
        const val NEW_SCORE = 0.5f
        const val SURE_SCORE = 0.6f
    }
}
