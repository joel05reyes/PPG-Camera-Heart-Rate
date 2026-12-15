package com.ppg.heartrate.processing

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

object PPGProcessor {

    // Criterios para aceptar una medición
    private const val MIN_PEAKS = 3
    private const val MIN_BPM = 40f
    private const val MAX_BPM = 180f
    private const val MAX_INTERVAL_DEVIATION = 0.25f  // desviación media / mediana
    private const val MIN_PERIODICITY = 0.5f          // autocorrelación a un latido

    data class PPGResult(
        val rawR: FloatArray,
        val rawG: FloatArray,
        val rawB: FloatArray,
        val filtR: FloatArray,
        val filtG: FloatArray,
        val filtB: FloatArray,
        val peakIndices: List<Int>,
        val bpm: Float,
        val durationSeconds: Float,
        val fps: Float,
        val isValid: Boolean
    )

    /** Entry point. frames = list of (meanR, meanG, meanB) per video frame. */
    fun process(frames: List<Triple<Float, Float, Float>>, fps: Float): PPGResult {
        // --- 1. Recorte Inicial (Descartar los primeros 2 segundos para estabilidad) ---
        val skipFrames = (2.0f * fps).toInt().coerceAtLeast(0)
        val effectiveSkip = skipFrames.coerceAtMost(frames.size / 2)
        val trimmedFrames = frames.drop(effectiveSkip)

        val n = trimmedFrames.size
        android.util.Log.d("PPGProcessor", "Processing $n frames at $fps FPS (skipped $effectiveSkip)")

        val rawR = FloatArray(n) { trimmedFrames[it].first }
        val rawG = FloatArray(n) { trimmedFrames[it].second }
        val rawB = FloatArray(n) { trimmedFrames[it].third }

        // --- 2. Eliminación de DC ---
        val meanR = rawR.average().toFloat()
        val meanG = rawG.average().toFloat()
        val meanB = rawB.average().toFloat()

        val centeredR = FloatArray(n) { rawR[it] - meanR }
        val centeredG = FloatArray(n) { rawG[it] - meanG }
        val centeredB = FloatArray(n) { rawB[it] - meanB }

        // --- 3. Filtrado Zero-Phase ---

        val filtR = filterZeroPhase(centeredR, fps, 0.4f, 4.0f)
        val filtG = filterZeroPhase(centeredG, fps, 0.4f, 4.0f)
        val filtB = filterZeroPhase(centeredB, fps, 0.4f, 4.0f)

        if (n < 5) {
            return PPGResult(
                rawR, rawG, rawB, filtR, filtG, filtB, emptyList(),
                bpm = 0f, durationSeconds = n / fps, fps = fps, isValid = false
            )
        }

        // --- 4. Normalización ---
        normalizeSignalToFullRange(filtR)
        normalizeSignalToFullRange(filtG)
        normalizeSignalToFullRange(filtB)

        // --- 5. Detección de Picos (canal R) ---
        val peaks = detectPeaks(filtR, fps)
        android.util.Log.d("PPGProcessor", "Detected ${peaks.size} peaks: $peaks")

        // --- 6. Cálculo de BPM Robusto (Mediana de Intervalos RR) ---
        val durationSec = n / fps
        var bpm = 0f

        if (peaks.size >= 2) {
            val intervalsSec = mutableListOf<Float>()

            for (i in 1 until peaks.size) {
                val framesBetween = peaks[i] - peaks[i - 1]
                val timeBetweenSec = framesBetween / fps
                intervalsSec.add(timeBetweenSec)
            }

            // La mediana ignora falsos positivos (intervalos cortos) o falsos negativos (intervalos largos)
            intervalsSec.sort()
            val medianIntervalSec = if (intervalsSec.size % 2 == 0) {
                (intervalsSec[intervalsSec.size / 2 - 1] + intervalsSec[intervalsSec.size / 2]) / 2f
            } else {
                intervalsSec[intervalsSec.size / 2]
            }

            if (medianIntervalSec > 0f) {
                bpm = 60f / medianIntervalSec
            }

            android.util.Log.d("PPGProcessor", "BPM Calculation: medianInterval=${medianIntervalSec}s, bpm=$bpm")
        }

        return PPGResult(
            rawR = rawR, rawG = rawG, rawB = rawB,
            filtR = filtR, filtG = filtG, filtB = filtB,
            peakIndices = peaks,
            bpm = bpm,
            durationSeconds = durationSec,
            fps = fps,
            isValid = isReliable(filtR, peaks, bpm, fps)
        )
    }

    // -------------------------------------------------------------------------
    // Validación
    // -------------------------------------------------------------------------

    /**
     * Distingue un pulso de ruido: exige picos suficientes, un ritmo plausible,
     * intervalos parecidos entre sí y que la onda se repita en cada latido.
     */
    private fun isReliable(signal: FloatArray, peaks: List<Int>, bpm: Float, fps: Float): Boolean {
        if (peaks.size < MIN_PEAKS || bpm < MIN_BPM || bpm > MAX_BPM) return false

        val beatFrames = 60f * fps / bpm
        val deviation = peaks.zipWithNext { a, b -> abs((b - a) - beatFrames) }.average() / beatFrames
        if (deviation > MAX_INTERVAL_DEVIATION) return false

        return periodicity(signal, beatFrames.roundToInt()) >= MIN_PERIODICITY
    }

    /** Autocorrelación normalizada de la señal con un desfase de lag muestras. */
    private fun periodicity(signal: FloatArray, lag: Int): Double {
        if (lag <= 0 || lag >= signal.size) return 0.0
        val mean = signal.average()
        var cross = 0.0
        var energyA = 0.0
        var energyB = 0.0
        for (i in 0 until signal.size - lag) {
            val a = signal[i] - mean
            val b = signal[i + lag] - mean
            cross += a * b
            energyA += a * a
            energyB += b * b
        }
        val energy = sqrt(energyA * energyB)
        return if (energy > 0.0) cross / energy else 0.0
    }

    // -------------------------------------------------------------------------
    // Filtros IIR
    // -------------------------------------------------------------------------

    private fun filterZeroPhase(x: FloatArray, fs: Float, fl: Float, fh: Float): FloatArray {
        var hp = highpass2(x, fs, fl)
        hp = highpass2(hp.reversedArray(), fs, fl).reversedArray()

        var lp = lowpass2(hp, fs, fh)
        lp = lowpass2(lp.reversedArray(), fs, fh).reversedArray()

        return lp
    }

    private fun normalizeSignalToFullRange(s: FloatArray) {
        if (s.isEmpty()) return
        val min = s.minOrNull() ?: -1f
        val max = s.maxOrNull() ?: 1f
        val range = max - min
        if (range > 0) {
            for (i in s.indices) {
                s[i] = 2f * (s[i] - min) / range - 1f
            }
        }
    }

    private fun highpass2(x: FloatArray, fs: Float, fc: Float): FloatArray {
        val wc = 2.0 * Math.PI * fc / fs
        val k = Math.tan(wc / 2)
        val sqrt2 = sqrt(2.0)
        val denom = k * k + sqrt2 * k + 1.0
        val b0 = 1.0 / denom
        val b1 = -2.0 * b0
        val b2 = b0
        val a1 = 2.0 * (k * k - 1.0) / denom
        val a2 = (k * k - sqrt2 * k + 1.0) / denom
        return applyIIR(x, b0, b1, b2, a1, a2)
    }

    private fun lowpass2(x: FloatArray, fs: Float, fc: Float): FloatArray {
        val wc = 2.0 * Math.PI * fc / fs
        val k = Math.tan(wc / 2)
        val sqrt2 = sqrt(2.0)
        val denom = k * k + sqrt2 * k + 1.0
        val b0 = (k * k) / denom
        val b1 = 2.0 * b0
        val b2 = b0
        val a1 = 2.0 * (k * k - 1.0) / denom
        val a2 = (k * k - sqrt2 * k + 1.0) / denom
        return applyIIR(x, b0, b1, b2, a1, a2)
    }

    private fun applyIIR(
        x: FloatArray,
        b0: Double, b1: Double, b2: Double,
        a1: Double, a2: Double
    ): FloatArray {
        val n = x.size
        val y = FloatArray(n)
        var w1 = 0.0
        var w2 = 0.0

        for (i in 0 until n) {
            val xi = x[i].toDouble()
            val w0 = xi - a1 * w1 - a2 * w2
            y[i] = (b0 * w0 + b1 * w1 + b2 * w2).toFloat()
            w2 = w1
            w1 = w0
        }
        return y
    }

    private fun detectPeaks(signal: FloatArray, fps: Float): List<Int> {
        val n = signal.size
        if (n < 5) return emptyList()

        // 1. Umbral Base: Solo consideramos la porción superior de la onda
        val mean = signal.average().toFloat()
        val std = sqrt(signal.map { (it - mean) * (it - mean) }.average()).toFloat()
        val threshold = mean + 0.2f * std

        // 2. Distancia Mínima (Refractory Period):
        // 0.35 segundos equivale a un ritmo máximo teórico de ~170 BPM.
        // Esto previene matemáticamente que la muesca dicrótica sea catalogada como pico.
        val minDistFrames = (0.35f * fps).toInt().coerceAtLeast(1)

        val peaks = mutableListOf<Int>()

        for (i in 1 until n - 1) {
            // Evaluamos si es un máximo local que supera el ruido base
            if (signal[i] > threshold && signal[i] > signal[i - 1] && signal[i] > signal[i + 1]) {

                // Comprobación estricta de vecindad (Windowed Maximum)
                var isHighestInWindow = true
                val startWindow = (i - minDistFrames).coerceAtLeast(0)
                val endWindow = (i + minDistFrames).coerceAtMost(n - 1)

                for (j in startWindow..endWindow) {
                    if (i != j && signal[j] >= signal[i]) {
                        isHighestInWindow = false
                        break
                    }
                }

                if (isHighestInWindow) {
                    // Prevenir inserciones duplicadas muy cercanas por seguridad
                    if (peaks.isEmpty() || (i - peaks.last() >= minDistFrames)) {
                        peaks.add(i)
                    } else if (signal[i] > signal[peaks.last()]) {
                        // Si hay colisión temporal, conservamos el de mayor amplitud
                        peaks[peaks.lastIndex] = i
                    }
                }
            }
        }
        return peaks
    }
}
