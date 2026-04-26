package com.example.localllmtest

import android.Manifest
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import androidx.annotation.RequiresPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AudioCaptureManager {

    companion object {
        private const val TAG = "AudioCaptureManager"
        const val SAMPLE_RATE = 16000
        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
    }

    private var audioRecord: AudioRecord? = null
    @Volatile private var isRecording = false

    /**
     * Starts recording. Must be called from a coroutine — captures on Dispatchers.IO.
     * Returns when stopRecording() is called, yielding a normalized FloatArray.
     */
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    suspend fun startRecording(): FloatArray = withContext(Dispatchers.IO) {
        val minBufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        // Use 2x min buffer for stability
        val readBufferSize = minBufferSize * 2

        val record = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            CHANNEL_CONFIG,
            AUDIO_FORMAT,
            readBufferSize
        ).also { audioRecord = it }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            throw IllegalStateException("AudioRecord failed to initialize. Check RECORD_AUDIO permission.")
        }

        val outputStream = ByteArrayOutputStream()
        val readBuffer = ByteArray(readBufferSize)

        record.startRecording()
        isRecording = true
        Log.i(TAG, "Recording started")

        // Read loop — runs until stopRecording() sets isRecording = false
        while (isRecording) {
            val bytesRead = record.read(readBuffer, 0, readBuffer.size)
            if (bytesRead > 0) {
                outputStream.write(readBuffer, 0, bytesRead)
            }
        }

        record.stop()
        record.release()
        audioRecord = null
        Log.i(TAG, "Recording stopped, converting PCM to float")

        // Convert raw 16-bit PCM bytes to normalized FloatArray for ONNX
        pcm16BytesToFloat(outputStream.toByteArray())
    }

    fun stopRecording() {
        isRecording = false
    }

    /**
     * Converts raw 16-bit little-endian PCM bytes to FloatArray normalized in [-1.0, 1.0].
     * Android AudioRecord always outputs little-endian PCM16.
     */
    private fun pcm16BytesToFloat(pcmBytes: ByteArray): FloatArray {
        val shortCount = pcmBytes.size / 2
        val floatArray = FloatArray(shortCount)
        val byteBuffer = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until shortCount) {
            // Normalize: Short.MAX_VALUE = 32767
            floatArray[i] = byteBuffer.short / 32768.0f
        }
        return floatArray
    }
}