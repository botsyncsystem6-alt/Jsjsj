package com.visionoverlay.detector

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Estado compartilhado em memória, dentro do mesmo processo do app.
 *
 * O DetectionService escreve aqui a cada frame processado; a MainActivity e a
 * OverlayView apenas leem. Não há IPC, broadcast entre apps nem qualquer
 * canal de rede: tudo acontece dentro do próprio processo do aplicativo.
 */
object DetectionState {

    /**
     * As caixas em [tracks] usam coordenadas normalizadas (0..1), fração da
     * largura/altura da tela — não pixels absolutos. Isso elimina qualquer
     * dependência da resolução de captura: quem desenha (OverlayView) apenas
     * multiplica pela sua própria largura/altura em pixels.
     */
    data class Frame(val tracks: List<Tracker.Track>)

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning

    private val _frame = MutableStateFlow(Frame(emptyList()))
    val frame: StateFlow<Frame> = _frame

    fun setRunning(running: Boolean) {
        _isRunning.value = running
        if (!running) {
            // Requisito: remover imediatamente os desenhos quando a detecção para.
            _frame.value = Frame(emptyList())
        }
    }

    fun publish(tracks: List<Tracker.Track>) {
        _frame.value = Frame(tracks)
    }

    fun clear() {
        _frame.value = Frame(emptyList())
    }
}
