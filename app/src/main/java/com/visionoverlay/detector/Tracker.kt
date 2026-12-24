package com.visionoverlay.detector

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Acompanha cada pessoa entre os frames.
 *
 * - Uma caixa nova só nasce com confiança alta (ou é confirmada no 2º frame).
 * - Uma caixa existente se mantém com confiança menor (não pisca).
 * - Suavização adaptativa: parada = firme; em movimento = segue sem atraso.
 * - Some rápido quando a pessoa sai da tela (tempo, não número de frames).
 */
class Tracker {

    data class Track(
        val id: Int,
        val box: Box,
        val score: Float,
        /** Velocidade do centro, em fração da tela por milissegundo. */
        val vx: Float,
        val vy: Float,
        /** Instante (uptime, ms) do frame em que foi vista pela última vez. */
        val seenAt: Long,
        val confirmed: Boolean,
        val misses: Int
    )

    private var tracks = ArrayList<Track>()
    private var nextId = 0

    fun update(detections: List<Detection>, now: Long): List<Track> {
        class Pair(val t: Int, val d: Int, val quality: Float)

        val pairs = ArrayList<Pair>()
        for (t in tracks.indices) {
            val track = tracks[t]
            val dt = (now - track.seenAt).coerceIn(0L, 250L)
            val predicted = track.box.shifted(track.vx * dt, track.vy * dt)
            for (d in detections.indices) {
                val box = detections[d].box
                val iou = predicted.iou(box)
                val distance = hypot(predicted.cx - box.cx, predicted.cy - box.cy)
                val similar = box.height < predicted.height * 1.6f && predicted.height < box.height * 1.6f
                val near = similar && distance < predicted.width * 0.8f
                if (iou > 0.25f || near) pairs.add(Pair(t, d, iou + if (near) 0.1f else 0f))
            }
        }
        pairs.sortByDescending { it.quality }

        val match = HashMap<Int, Int>()
        val used = HashSet<Int>()
        for (p in pairs) {
            if (p.t !in match && p.d !in used) {
                match[p.t] = p.d
                used.add(p.d)
            }
        }

        val next = ArrayList<Track>()
        for (t in tracks.indices) {
            val old = tracks[t]
            val d = match[t]
            if (d != null) {
                next.add(follow(old, detections[d], now))
            } else {
                val missed = old.copy(misses = old.misses + 1)
                val age = now - old.seenAt
                val alive = old.confirmed && !(missed.misses >= 2 && age >= 200L) && age < 600L
                if (alive) next.add(missed)
            }
        }
        for (d in detections.indices) {
            val det = detections[d]
            if (d in used || det.score < NEW_SCORE) continue
            // Não cria segunda caixa sobre alguém que já está marcado.
            if (next.any { it.box.iou(det.box) > 0.5f }) continue
            next.add(Track(nextId++, det.box, det.score, 0f, 0f, now, det.score >= SURE_SCORE, 0))
        }
        tracks = next
        return next.filter { it.confirmed }
    }

    private fun follow(old: Track, det: Detection, now: Long): Track {
        val dt = (now - old.seenAt).coerceAtLeast(1L)
        val motion = hypot(det.box.cx - old.box.cx, det.box.cy - old.box.cy) /
            maxOf(old.box.height, 0.01f)
        val resize = abs(det.box.height - old.box.height) / maxOf(old.box.height, 0.01f)
        val alpha = (0.45f + 6f * maxOf(motion, resize)).coerceAtMost(1f)
        val box = old.box.lerp(det.box, alpha)
        val still = motion < 0.015f || dt > 500L
        val vx = if (still) 0f else 0.5f * old.vx + 0.5f * (box.cx - old.box.cx) / dt
        val vy = if (still) 0f else 0.5f * old.vy + 0.5f * (box.cy - old.box.cy) / dt
        return Track(old.id, box, det.score, vx, vy, now, true, 0)
    }

    /** Há algo pendente: vale rodar o modelo de novo mesmo com a tela parada. */
    fun needsAnotherPass(): Boolean = tracks.any { !it.confirmed || it.misses > 0 }

    fun reset() = tracks.clear()

    companion object {
        const val NEW_SCORE = 0.45f
        const val SURE_SCORE = 0.65f
    }
}
