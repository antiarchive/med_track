package com.example.localllmtest

import kotlin.math.*

class AudioPreprocessor {
    companion object {
        const val SAMPLE_RATE = 16000
        const val N_FFT = 512 // Next power of 2 for Radix-2 FFT (window is 400)
        const val HOP_LENGTH = 160
        const val WINDOW_SIZE = 400
        const val N_MELS = 128
        const val F_MIN = 0.0f
        const val F_MAX = 8000.0f
    }

    private val melFilterbank: Array<FloatArray>
    private val window: FloatArray

    init {
        melFilterbank = createMelFilterbank()
        window = createHannWindow(WINDOW_SIZE)
    }

    /**
     * Converts raw 16kHz audio into a flat 1D array representing the 2D Log-Mel Spectrogram.
     */
    fun extractLogMelSpectrogram(audio: FloatArray): FloatArray {
        // Pad or truncate to ensure we have enough audio for at least one frame
        val safeAudio = if (audio.size < WINDOW_SIZE) FloatArray(WINDOW_SIZE) { i -> audio.getOrElse(i) { 0f } } else audio

        val numFrames = 1 + (safeAudio.size - WINDOW_SIZE) / HOP_LENGTH
        val flatSpectrogram = FloatArray(numFrames * N_MELS)
        val frame = FloatArray(N_FFT)

        for (i in 0 until numFrames) {
            val start = i * HOP_LENGTH

            // 1. Apply Hann window and zero-pad to N_FFT
            for (j in 0 until N_FFT) {
                frame[j] = if (j < WINDOW_SIZE) safeAudio[start + j] * window[j] else 0f
            }

            // 2. Compute Power Spectrum
            val powerSpec = computePowerSpectrum(frame)

            // 3. Apply 128-bin Mel Filterbank and Log compression
            for (m in 0 until N_MELS) {
                var melEnergy = 0f
                for (k in 0..N_FFT / 2) {
                    melEnergy += powerSpec[k] * melFilterbank[m][k]
                }
                // Using natural log with an epsilon to prevent -Infinity
                flatSpectrogram[i * N_MELS + m] = ln(max(melEnergy, 1e-5f))
            }
        }
        return flatSpectrogram
    }

    private fun computePowerSpectrum(frame: FloatArray): FloatArray {
        val n = frame.size
        val real = frame.copyOf()
        val imag = FloatArray(n)

        // Bit-reversal permutation
        var j = 0
        for (i in 0 until n - 1) {
            if (i < j) {
                val tempR = real[i]
                real[i] = real[j]
                real[j] = tempR
            }
            var k = n / 2
            while (k <= j) {
                j -= k
                k /= 2
            }
            j += k
        }

        // Cooley-Tukey Radix-2 FFT
        var step = 2
        while (step <= n) {
            val halfStep = step / 2
            val angle = -2.0 * PI / step
            val wBaseR = cos(angle).toFloat()
            val wBaseI = sin(angle).toFloat()

            for (i in 0 until n step step) {
                var wR = 1f
                var wI = 0f
                for (k in 0 until halfStep) {
                    val u = i + k
                    val v = i + k + halfStep

                    val tR = wR * real[v] - wI * imag[v]
                    val tI = wR * imag[v] + wI * real[v]

                    real[v] = real[u] - tR
                    imag[v] = imag[u] - tI

                    real[u] += tR
                    imag[u] += tI

                    val nextWR = wR * wBaseR - wI * wBaseI
                    wI = wR * wBaseI + wI * wBaseR
                    wR = nextWR
                }
            }
            step *= 2
        }

        // Compute magnitude squared
        val power = FloatArray(n / 2 + 1)
        for (i in 0..n / 2) {
            power[i] = (real[i] * real[i] + imag[i] * imag[i]) / n
        }
        return power
    }

    private fun createHannWindow(size: Int): FloatArray {
        val win = FloatArray(size)
        for (i in 0 until size) {
            win[i] = (0.5 - 0.5 * cos(2.0 * PI * i / size)).toFloat()
        }
        return win
    }

    private fun hzToMel(hz: Float): Float = 2595.0f * log10(1.0f + hz / 700.0f)
    private fun melToHz(mel: Float): Float = 700.0f * (10.0f.pow(mel / 2595.0f) - 1.0f)

    private fun createMelFilterbank(): Array<FloatArray> {
        val numFreqs = N_FFT / 2 + 1
        val filterbank = Array(N_MELS) { FloatArray(numFreqs) }

        val minMel = hzToMel(F_MIN)
        val maxMel = hzToMel(F_MAX)
        val melStep = (maxMel - minMel) / (N_MELS + 1)

        val melPoints = FloatArray(N_MELS + 2) { minMel + it * melStep }
        val hzPoints = FloatArray(N_MELS + 2) { melToHz(melPoints[it]) }
        val bin = IntArray(N_MELS + 2) { floor((N_FFT + 1) * hzPoints[it] / SAMPLE_RATE).toInt() }

        for (m in 1..N_MELS) {
            val start = bin[m - 1]
            val center = bin[m]
            val end = bin[m + 1]

            for (k in start until center) {
                filterbank[m - 1][k] = (k - start).toFloat() / (center - start)
            }
            for (k in center until end) {
                filterbank[m - 1][k] = (end - k).toFloat() / (end - center)
            }
        }
        return filterbank
    }
}