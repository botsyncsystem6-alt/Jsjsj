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
        /** Quantas análises já acharam a pessoa. */
        val hits: Int = 1,
        /** Análises seguidas sem encontrar a pessoa. */
        val misses: Int = 0,
        /** O conteúdo da caixa mudou de repente (corte de cena, pessoa sumiu). */
        val suspect: Boolean = false,
        /** Frames seguidos em que o rastreio perdeu a pessoa. */
        val lost: Int = 0,
        /** Movimento próprio por frame (fração da tela), sem contar a câmera. */
        val vx: Float = 0f,
        val vy: Float = 0f
    )

    private var tracks = ArrayList<Track>()
    private var nextId = 0

    /**
     * Só desenha quem a IA acabou de ver. Caixa "no embalo" aparecia como caixa
     * repetida ou vinda do nada; só quem já é firme aguenta uma falha.
     */
    val visible: List<Track>
        get() = tracks.filter {
            it.confirmed && it.lost < 4 && (it.misses == 0 || (it.misses == 1 && it.hits >= 3 && !it.suspect))
        }

    /** Onde cada um está agora. Guardar junto do frame que vai para a IA. */
    fun snapshot(): Map<Int, Box> = tracks.associate { it.id to it.box }

    fun follow(prev: GrayFrame, cur: GrayFrame, screen: Motion.Shift) {
        val next = ArrayList<Track>()
        for (t in tracks) {
            // Procura primeiro onde a pessoa deveria estar pelo embalo dela.
            val guess = Motion.Shift(screen.dx + t.vx * cur.width, screen.dy + t.vy * cur.height, true)
            val m = Motion.box(prev, cur, t.box, guess, 8)
            val use = if (m.ok) m else guess
            val box = t.box.shifted(use.dx / cur.width, use.dy / cur.height)
            if (box.cx !in 0f..1f || box.cy !in 0f..1f) continue
            val vx = if (m.ok) 0.5f * t.vx + 0.5f * (m.dx - screen.dx) / cur.width else 0.7f * t.vx
            val vy = if (m.ok) 0.5f * t.vy + 0.5f * (m.dy - screen.dy) / cur.height else 0.7f * t.vy
            next.add(t.copy(box = box, suspect = t.suspect || !m.ok, lost = if (m.ok) 0 else t.lost + 1, vx = vx, vy = vy))
        }
        tracks = unique(next.sortedByDescending { it.hits })
    }

    /**
     * @param detections posições no frame que a IA analisou.
     * @param then [snapshot] tirado nesse mesmo frame: a comparação é feita no mesmo
     *   instante, senão quem anda vira "outra pessoa" e a caixa duplica.
     * @param advance leva uma caixa nova daquele frame para o frame atual.
     * @param detectable false para quem é pequeno demais para a passada que rodou.
     */
    fun update(
        detections: List<Detection>,
        then: Map<Int, Box> = snapshot(),
        advance: (Box) -> Box = { it },
        detectable: (Box) -> Boolean = { true }
    ) {
        val before = tracks.map { then[it.id] ?: it.box }
        val chosen = HashMap<Int, Int>()
        val used = HashSet<Int>()
        val reattached = HashSet<Int>()

        // 1ª volta: quem está no mesmo lugar. 2ª: quem andou demais (sem criar fantasma).
        for (round in 0..1) {
            class Match(val t: Int, val d: Int, val quality: Float)

            val matches = ArrayList<Match>()
            for (t in tracks.indices) for (d in detections.indices) {
                if (t in chosen || d in used) continue
                val a = before[t]
                val b = detections[d].box
                val dx = abs(a.cx - b.cx)
                val dy = abs(a.cy - b.cy)
                val iou = a.iou(b)
                val similar = b.height < a.height * 1.6f && a.height < b.height * 1.6f
                val ok = if (round == 0) {
                    iou > 0.25f || a.samePerson(b) || (similar && dx < a.width * 0.8f && dy < a.height * 0.35f)
                } else {
                    detections[d].score >= NEW_SCORE && similar &&
                        dx < a.width * 2f && dy < a.height * 0.35f
                }
                if (ok) matches.add(Match(t, d, iou - hypot(dx, dy)))
            }
            matches.sortByDescending { it.quality }
            for (m in matches) {
                if (m.t !in chosen && m.d !in used) {
                    chosen[m.t] = m.d
                    used.add(m.d)
                    if (round == 1) reattached.add(m.t)
                }
            }
        }

        val matched = ArrayList<Track>()
        val coasting = ArrayList<Track>()
        for (t in tracks.indices) {
            val old = tracks[t]
            val d = chosen[t]
            if (d != null) {
                val det = detections[d]
                // O quanto o rastreio já andou desde o frame analisado.
                val target = det.box.shifted(old.box.cx - before[t].cx, old.box.cy - before[t].cy)
                val size = maxOf(old.box.height, 0.01f)
                val diff = maxOf(
                    hypot(target.cx - old.box.cx, target.cy - old.box.cy),
                    abs(target.height - old.box.height)
                ) / size
                val gain = when {
                    t in reattached -> 1f
                    // Só um pedaço apareceu (alguém passou na frente): não encolhe de uma vez.
                    target.height < old.box.height * 0.7f && old.box.samePerson(target) -> 0.2f
                    // Diferença mínima (rápida x completa): não mexe, senão a caixa
                    // parada treme e o redesenho gera frames novos sem parar.
                    diff < STILL -> 0f
                    // Parada = firme; diferente = vai direto para o lugar certo.
                    else -> (0.35f + 6f * diff).coerceAtMost(1f)
                }
                matched.add(
                    old.copy(
                        box = old.box.lerp(target, gain), score = det.score, confirmed = true,
                        hits = old.hits + 1, misses = 0, suspect = false, lost = 0
                    )
                )
            } else if (!detectable(before[t])) {
                coasting.add(old)
            } else if (old.confirmed) {
                val limit = if (old.suspect) 0 else if (old.hits >= 3) 2 else 1
                if (old.misses < limit) coasting.add(old.copy(misses = old.misses + 1))
            }
        }

        val fresh = ArrayList<Track>()
        for (d in detections.indices) {
            val det = detections[d]
            if (d in used || det.score < NEW_SCORE) continue
            val box = advance(det.box)
            if ((matched + coasting + fresh).any { it.box.samePerson(box) }) continue
            fresh.add(Track(nextId++, box, det.score, confirmed = det.score >= SURE_SCORE))
        }
        // Apareceu alguém novo do lado de uma caixa sem dono: é a mesma pessoa que andou.
        coasting.removeAll { c ->
            fresh.any { n ->
                abs(c.box.cx - n.box.cx) < c.box.width * 3f && abs(c.box.cy - n.box.cy) < c.box.height * 0.5f &&
                    n.box.height < c.box.height * 1.6f && c.box.height < n.box.height * 1.6f
            }
        }
        // Quem a IA acabou de ver tem prioridade sobre quem só está no embalo.
        tracks = unique(matched.sortedByDescending { it.hits } + fresh + coasting)
    }

    /** Uma caixa por pessoa; fica a primeira da lista. */
    private fun unique(list: List<Track>): ArrayList<Track> {
        val kept = ArrayList<Track>()
        for (t in list) if (kept.none { it.box.samePerson(t.box) }) kept.add(t)
        return kept
    }

    /** Há algo pendente: vale rodar a IA de novo mesmo com a tela parada. */
    fun needsAnotherPass(): Boolean = tracks.any { !it.confirmed || it.misses > 0 }

    fun reset() = tracks.clear()

    companion object {
        /** Fração da altura da pessoa abaixo da qual a correção é ignorada. */
        const val STILL = 0.025f
        /** Abaixo disto não cria caixa nova. */
        const val NEW_SCORE = 0.35f
        /** A partir disto a caixa aparece já na primeira análise. */
        const val SURE_SCORE = 0.55f
    }
}
