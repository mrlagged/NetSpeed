package io.github.mrlagged.netspeed

/** Uma instância por sessão. Consuma o resultado no mesmo coletor antes da próxima amostra. */
class Engine {
    private val output = LongArray(6)
    // Prefixo de saída + ms, rx, tx, modo e início da ociosidade. Nunca expor a base ao consumidor.
    private val frame = LongArray(output.size + 5)

    init {
        reset()
    }

    /**
     * Contadores cumulativos em bytes, ms monotônico (elapsedRealtime).
     * Modos: 0 adaptativo, 1 rápido, 2 econômico. Trocar de modo estabelece nova base.
     * Retorna sempre o mesmo array: [down B/s, up B/s, bytes da sessão, próximo intervalo ms,
     * estado (0 base, 1 válido, 2 indisponível), combinado B/s]. Copie se precisar reter.
     */
    @Synchronized
    fun sample(rx: Long, tx: Long, ms: Long, mode: Int): LongArray {
        check(NativeEngine.sample(frame, rx, tx, ms, mode)) { "Buffer JNI incompatível" }
        return frame.copyInto(output, endIndex = output.size)
    }

    /** Chame ao pausar ou antes de retomar. O tráfego da pausa não entra na sessão. */
    @Synchronized
    fun reset() {
        frame[output.size] = -1L // Invalida apenas o instante da base, não os bytes da sessão.
    }

    companion object {
        /** Centésimos de kB/s (bits = false) ou Mbps (true), arredondados ao mais próximo. */
        fun scale(bytesPerSec: Long, bits: Boolean): Long = NativeEngine.scale(bytesPerSec, bits)
    }
}

private object NativeEngine {
    init {
        System.loadLibrary("netspeed")
    }

    external fun sample(frame: LongArray, rx: Long, tx: Long, ms: Long, mode: Int): Boolean
    external fun scale(bytesPerSec: Long, bits: Boolean): Long
}
