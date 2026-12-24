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

    /**
     * As duas caixas são a mesma pessoa? Além da sobreposição comum, pega o caso
     * "tronco dentro do corpo inteiro", que tem IoU baixo e virava caixa dupla.
     */
    fun samePerson(o: Box): Boolean {
        val inter = intersection(o)
        if (inter <= 0f) return false
        if (iou(o) > 0.5f) return true
        // Quase toda dentro da outra e de tamanho parecido: é repetida.
        if (inter > 0.85f * minOf(area, o.area) && minOf(area, o.area) > 0.5f * maxOf(area, o.area)) return true
        // Uma quase toda dentro da outra, no mesmo eixo e com a cabeça (ou os pés) no mesmo lugar.
        if (inter < 0.75f * minOf(area, o.area)) return false
        if (kotlin.math.abs(cx - o.cx) > 0.3f * maxOf(width, o.width)) return false
        val h = maxOf(height, o.height)
        return kotlin.math.abs(top - o.top) < 0.15f * h || kotlin.math.abs(bottom - o.bottom) < 0.06f * h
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
    val box: Box,
    val score: Float
)
