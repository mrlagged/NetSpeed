package io.github.mrlagged.netspeed

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EngineTest {
    // Vetores de core/src/lib.rs. Comparar antes da próxima chamada: a saída é reutilizada.
    private fun Engine.step(rx: Long, tx: Long, ms: Long, mode: Int, vararg expected: Long) {
        assertArrayEquals("rx=$rx tx=$tx ms=$ms mode=$mode", expected, sample(rx, tx, ms, mode))
    }

    @Test
    fun irregularIntervalsAndIndependentDirections() {
        val engine = Engine()
        engine.step(100, 25, 0, 0, 0, 0, 0, 1000, 0, 0)
        engine.step(1600, 400, 1250, 0, 1200, 300, 1875, 1000, 1, 1500)
        engine.step(1850, 400, 1450, 0, 1250, 0, 2125, 1000, 1, 1250)
        engine.step(1850, 401, 2450, 0, 0, 1, 2126, 1000, 1, 1)
    }

    @Test
    fun combinedRateUsesUnroundedDeltas() {
        val engine = Engine()
        engine.sample(0, 0, 0, 0)
        engine.step(1, 1, 1500, 0, 0, 0, 2, 1000, 1, 1)
    }

    @Test
    fun adaptiveIdleWakesEvenBelowOneBytePerSecond() {
        val engine = Engine()
        engine.sample(0, 0, 0, 0)
        engine.step(0, 0, 9999, 0, 0, 0, 0, 1000, 1, 0)
        engine.step(0, 0, 10000, 0, 0, 0, 0, 5000, 1, 0)
        engine.step(0, 1, 15000, 0, 0, 0, 1, 1000, 1, 0)
        engine.step(0, 1, 24999, 0, 0, 0, 1, 1000, 1, 0)
        engine.step(0, 1, 25000, 0, 0, 0, 1, 5000, 1, 0)
    }

    @Test
    fun fixedModesAndModeChange() {
        val engine = Engine()
        engine.sample(0, 0, 0, 1)
        engine.step(0, 0, 20000, 1, 0, 0, 0, 1000, 1, 0)
        engine.step(99, 0, 21000, 2, 0, 0, 0, 5000, 0, 0)
        engine.step(99, 5, 26000, 2, 0, 1, 5, 5000, 1, 1)
        engine.step(99, 8, 27000, 0, 0, 0, 5, 1000, 0, 0)
    }

    @Test
    fun counterOrClockRegressionReplacesBaseline() {
        for ((rx, tx, ms) in listOf(
            Triple(9L, 99L, 2000L), Triple(99L, 9L, 2000L),
            Triple(99L, 99L, 1000L), Triple(99L, 99L, 1L),
        )) {
            val engine = Engine()
            engine.sample(9, 9, 0, 0)
            engine.sample(10, 10, 1000, 0)
            engine.step(rx, tx, ms, 0, 0, 0, 2, 1000, 0, 0)
            engine.step(rx + 1, tx, ms + 1000, 0, 1, 0, 3, 1000, 1, 1)
        }
    }

    @Test
    fun unavailableIsNotZeroAndBreaksContinuity() {
        for (input in listOf(
            longArrayOf(-1, 0, 2, 0), longArrayOf(0, -1, 2, 0),
            longArrayOf(0, 0, -1, 0), longArrayOf(0, 0, 2, 3),
        )) {
            val (rx, tx, ms, mode) = input
            val engine = Engine()
            engine.sample(0, 0, 0, 0)
            engine.sample(1, 0, 1, 0)
            engine.step(rx, tx, ms, mode.toInt(), 0, 0, 1, 1000, 2, 0)
            engine.step(100, 100, 3, 0, 0, 0, 1, 1000, 0, 0)
        }
    }

    @Test
    fun resetExcludesPauseButOnlyNewEngineClearsSession() {
        val engine = Engine()
        val output = engine.sample(0, 0, 0, 0)
        assertSame(output, engine.sample(5, 5, 1000, 0))
        output.fill(-1)
        engine.reset()
        engine.step(900, 900, 60000, 0, 0, 0, 10, 1000, 0, 0)
        engine.step(901, 900, 61000, 0, 1, 0, 11, 1000, 1, 1)
        val other = Engine().sample(901, 900, 61000, 0)
        assertNotSame(output, other)
        assertArrayEquals(longArrayOf(0, 0, 0, 1000, 0, 0), other)
        engine.step(902, 900, 62000, 0, 1, 0, 12, 1000, 1, 1)
    }

    @Test
    fun ratesAndSessionSaturateOnlyAfterWideArithmetic() {
        val max = Long.MAX_VALUE
        val engine = Engine()
        engine.sample(0, 0, 0, 1)
        engine.step(max, max, 1, 1, max, max, max, 1000, 1, max)
        engine.sample(0, 0, 2, 1)
        engine.step(1, 0, 1002, 1, 1, 0, max, 1000, 1, 1)
        val slow = Engine()
        slow.sample(0, 0, 0, 2)
        slow.step(max, max, 4000, 2, max / 4, max / 4, max, 5000, 1, max / 2)
    }

    @Test
    fun decimalHundredthsRoundHalfUpWithoutOverflow() {
        assertEquals(0L, Engine.scale(-1, false))
        assertEquals(0L, Engine.scale(4, false))
        assertEquals(1L, Engine.scale(5, false))
        assertEquals(100L, Engine.scale(1000, false))
        assertEquals(0L, Engine.scale(624, true))
        assertEquals(1L, Engine.scale(625, true))
        assertEquals(100L, Engine.scale(125_000, true))
        assertEquals(922_337_203_685_477_581L, Engine.scale(Long.MAX_VALUE, false))
        assertEquals(7_378_697_629_483_821L, Engine.scale(Long.MAX_VALUE, true))
    }

    @Test
    fun compactPreservesUnitAndSwitchesPrecisionAtThresholds() {
        assertEquals("0\nkB/s", Monitor.compact("0,00 kB/s"))
        assertEquals("<.1\nMbps", Monitor.compact("0,04 Mbps"))
        assertEquals("0.1\nMbps", Monitor.compact("0,05 Mbps"))
        assertEquals("9.9\nMB/s", Monitor.compact("9,94 MB/s"))
        assertEquals("10\nMB/s", Monitor.compact("9,95 MB/s"))
        assertEquals("999\nkB/s", Monitor.compact("999,49 kB/s"))
        assertEquals("999+\nkB/s", Monitor.compact("999,50 kB/s"))
    }
}
