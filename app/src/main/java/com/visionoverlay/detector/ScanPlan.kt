package com.visionoverlay.detector

/**
 * Qual tamanho de entrada usar em cada análise. A passada rápida (menor) pega e
 * acompanha as pessoas com pouco atraso; a completa, intercalada, acha as pequenas.
 */
class ScanPlan(val fast: Int, val full: Int, private val every: Int) {
    private var count = 0
    private var lastWasFull = false

    /** Tamanho para a próxima análise, ou null se não há nada a fazer. */
    fun next(newFrame: Boolean, pending: Boolean): Int? {
        val side = if (newFrame) {
            if (count++ % every == 0) full else fast
        } else {
            // Tela parada: garante uma passada completa no último frame.
            if (!pending && lastWasFull) return null
            full
        }
        lastWasFull = side == full
        return side
    }

    /** Pessoa grande o bastante (em pixels da entrada) para esta passada enxergar. */
    fun detectable(box: Box, side: Int, frameW: Int, frameH: Int): Boolean =
        side >= full || box.height * frameH * side / maxOf(frameW, frameH) >= 48f

    fun reset() {
        count = 0
        lastWasFull = false
    }
}
