package com.visionoverlay.detector

/** Retângulo simples (sem dependência do Android, para poder ser testado no computador). */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val cx get() = (left + right) / 2f
    val cy get() = (top + bottom) / 2f
    val area get() = maxOf(0f, width) * maxOf(0f, height)

    fun shifted(dx: Float, dy: Float) = Box(left + dx, top + dy, right + dx, bottom + dy)

    fun intersection(o: Box): Float =
        maxOf(0f, minOf(right, o.right) - maxOf(left, o.left)) *
            maxOf(0f, minOf(bottom, o.bottom) - maxOf(top, o.top))

    fun iou(o: Box): Float {
        val i = intersection(o)
        val u = area + o.area - i
        return if (u <= 0f) 0f else i / u
    }

    fun union(o: Box) =
        Box(minOf(left, o.left), minOf(top, o.top), maxOf(right, o.right), maxOf(bottom, o.bottom))

    fun lerp(o: Box, t: Float) = Box(
        left + (o.left - left) * t,
        top + (o.top - top) * t,
        right + (o.right - right) * t,
        bottom + (o.bottom - bottom) * t
    )
}

data class Detection(
    /** Caixa em coordenadas do frame capturado (pixels ou 0..1, conforme a etapa). */
    val box: Box,
    val score: Float,
    /** Bloco de origem. */
    val tile: Int = 0,
    /** true se a caixa encosta numa borda interna do bloco (pessoa cortada). */
    val cut: Boolean = false
)
