package com.example.service

import java.io.ByteArrayOutputStream
import kotlin.math.sqrt

object WavEncoder {
    const val SAMPLE_RATE = 16_000
    const val CHANNELS = 1
    const val BITS_PER_SAMPLE = 16

    /**
     * Computes normalized RMS amplitude [0f, 1f] for 16-bit PCM samples.
     */
    fun computeNormalizedRms(samples: ShortArray, length: Int): Float {
        if (length <= 0) return 0f
        var sumSq = 0.0
        for (i in 0 until length) {
            val s = samples[i].toDouble()
            sumSq += s * s
        }
        val rms = sqrt(sumSq / length)
        // Map typical speech RMS (~300..9000) to 0..1 smoothly
        return (rms / 6500.0).toFloat().coerceIn(0f, 1f)
    }

    /**
     * Checks whether a buffer contains meaningful audio above background noise floor.
     */
    fun hasSpeechEnergy(samples: ShortArray, length: Int, thresholdRms: Double = 140.0): Boolean {
        if (length <= 0) return false
        var sumSq = 0.0
        for (i in 0 until length) {
            val s = samples[i].toDouble()
            sumSq += s * s
        }
        val rms = sqrt(sumSq / length)
        return rms >= thresholdRms
    }

    /**
     * Encodes 16-bit mono PCM shorts into a standard 44-byte RIFF/WAVE ByteArray.
     */
    fun encodePcmToWav(pcmShorts: ShortArray, length: Int = pcmShorts.size): ByteArray {
        val dataSize = length * 2
        val totalDataLen = dataSize + 36
        val byteRate = SAMPLE_RATE * CHANNELS * BITS_PER_SAMPLE / 8
        val blockAlign = CHANNELS * BITS_PER_SAMPLE / 8

        val out = ByteArrayOutputStream(44 + dataSize)

        // RIFF header
        out.write(byteArrayOf('R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte()))
        writeIntLE(out, totalDataLen)
        out.write(byteArrayOf('W'.code.toByte(), 'A'.code.toByte(), 'V'.code.toByte(), 'E'.code.toByte()))

        // fmt subchunk
        out.write(byteArrayOf('f'.code.toByte(), 'm'.code.toByte(), 't'.code.toByte(), ' '.code.toByte()))
        writeIntLE(out, 16) // Subchunk1Size for PCM
        writeShortLE(out, 1) // AudioFormat = 1 (PCM)
        writeShortLE(out, CHANNELS)
        writeIntLE(out, SAMPLE_RATE)
        writeIntLE(out, byteRate)
        writeShortLE(out, blockAlign)
        writeShortLE(out, BITS_PER_SAMPLE)

        // data subchunk
        out.write(byteArrayOf('d'.code.toByte(), 'a'.code.toByte(), 't'.code.toByte(), 'a'.code.toByte()))
        writeIntLE(out, dataSize)

        val pcmBytes = ByteArray(dataSize)
        var idx = 0
        for (i in 0 until length) {
            val v = pcmShorts[i].toInt()
            pcmBytes[idx++] = (v and 0xFF).toByte()
            pcmBytes[idx++] = ((v ushr 8) and 0xFF).toByte()
        }
        out.write(pcmBytes)
        return out.toByteArray()
    }

    private fun writeIntLE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }

    private fun writeShortLE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
    }
}
