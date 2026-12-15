package com.ppg.heartrate.processing

import java.util.Random
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pruebas con señales sintéticas de 7 s, la misma duración que la captura. */
class PPGProcessorTest {

    private fun frames(fps: Float, red: (Double) -> Double): List<Triple<Float, Float, Float>> =
        List((7 * fps).toInt()) { i -> Triple(red(i / fps.toDouble()).toFloat(), 40f, 30f) }

    private fun pulse(bpm: Double, noise: Double = 0.2): (Double) -> Double {
        val rng = Random(7)
        return { t ->
            val phase = 2 * PI * bpm / 60.0 * t
            180.0 + sin(phase) + 0.3 * sin(2 * phase + 1.0) + noise * rng.nextGaussian()
        }
    }

    @Test
    fun estimatesHeartRate() {
        for (fps in listOf(30f, 60f)) {
            for (bpm in listOf(60.0, 75.0, 100.0, 120.0)) {
                val result = PPGProcessor.process(frames(fps, pulse(bpm)), fps)
                assertTrue("Rechazó $bpm BPM a $fps FPS", result.isValid)
                assertEquals("$bpm BPM a $fps FPS", bpm, result.bpm.toDouble(), 6.0)
            }
        }
    }

    @Test
    fun rejectsNoise() {
        var accepted = 0
        for (seed in 1L..100L) {
            val rng = Random(seed)
            val result = PPGProcessor.process(frames(30f) { 60.0 + rng.nextGaussian() }, 30f)
            if (result.isValid) accepted++
        }
        assertTrue("Aceptó $accepted de 100 señales de ruido", accepted <= 5)
    }

    @Test
    fun rejectsFlatSignal() {
        assertFalse(PPGProcessor.process(frames(30f) { 120.0 }, 30f).isValid)
    }

    @Test
    fun rejectsVeryShortVideo() {
        val short = frames(30f, pulse(75.0)).take(4)
        assertFalse(PPGProcessor.process(short, 30f).isValid)
        assertFalse(PPGProcessor.process(emptyList(), 30f).isValid)
    }
}
