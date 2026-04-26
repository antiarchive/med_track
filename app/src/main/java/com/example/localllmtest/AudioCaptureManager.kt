package com.example.localllmtest

import android.Manifest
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

    // NEW: Moved this out so both start and stop can see it
    private var outputStream = ByteArrayOutputStream()

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    suspend fun startRecording() = withContext(Dispatchers.IO) {
        val minBufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        val readBufferSize = minBufferSize * 2

        val record = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            CHANNEL_CONFIG,
            AUDIO_FORMAT,
            readBufferSize
        ).also { audioRecord = it }

        if (record.state != AudioRecord.STATE_INITIALIZED) return@withContext

        outputStream.reset() // Clear data from last session
        val readBuffer = ByteArray(readBufferSize)

        record.startRecording()
        isRecording = true
        Log.i(TAG, "Recording started")

        while (isRecording) {
            val bytesRead = record.read(readBuffer, 0, readBuffer.size)
            if (bytesRead > 0) {
                outputStream.write(readBuffer, 0, bytesRead)
            }
        }

        // Note: record.stop() is now handled in stopRecording()
    }

    fun stopRecording(): FloatArray {
        isRecording = false // This breaks the 'while' loop in startRecording

        audioRecord?.let {
            if (it.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                it.stop()
            }
            it.release()
        }
        audioRecord = null

        Log.i(TAG, "Recording stopped, converting PCM to float")

        // Grab the bytes we collected in the loop
        val rawBytes = outputStream.toByteArray()

        // Convert them to floats and return
        return pcm16BytesToFloat(rawBytes)
    }

    private fun pcm16BytesToFloat(pcmBytes: ByteArray): FloatArray {
        val shortCount = pcmBytes.size / 2
        val floatArray = FloatArray(shortCount)
        val byteBuffer = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until shortCount) {
            floatArray[i] = byteBuffer.short / 32768.0f
        }
        return floatArray
    }
}