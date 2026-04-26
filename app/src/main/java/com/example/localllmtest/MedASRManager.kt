package com.example.localllmtest

import android.content.Context
import android.util.Log
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.nio.FloatBuffer

class MedASRManager(private val context: Context) {

    companion object {
        private const val TAG = "MedASRManager"
        private const val MODEL_ASSET = "model-fp32.onnx"
        private const val VOCAB_ASSET = "vocab.json"
        // CTC blank token is index 0 for HuggingFace-exported Conformer/CTC models
        private const val BLANK_TOKEN_ID = 0
    }

    // OrtEnvironment and OrtSession are expensive — keep alive for manager lifecycle
    private val ortEnv: OrtEnvironment = OrtEnvironment.getEnvironment()
    private lateinit var ortSession: OrtSession

    // id (Int) -> SentencePiece piece string (e.g. "▁hello", "world", "<blank>")
    private lateinit var vocab: Map<Int, String>
    private val audioPreprocessor = AudioPreprocessor()

    fun initialize() {
        // 1. Check if model is already copied to internal storage to save time on future launches
        val modelFile = java.io.File(context.filesDir, MODEL_ASSET)
        if (!modelFile.exists()) {
            Log.i(TAG, "Copying ONNX model to internal storage...")
            context.assets.open(MODEL_ASSET).use { inputStream ->
                modelFile.outputStream().use { outputStream ->
                    inputStream.copyTo(outputStream)
                }
            }
        }

        // 2. Load ONNX directly from the file path, NOT a byte array
        ortSession = ortEnv.createSession(modelFile.absolutePath, OrtSession.SessionOptions())

        Log.i(TAG, "ONNX inputs: ${ortSession.inputNames}")
        Log.i(TAG, "ONNX outputs: ${ortSession.outputNames}")

        // 3. Load vocab (JSON Array)
        val vocabJson = context.assets.open(VOCAB_ASSET).bufferedReader().readText()
        val jsonArray = org.json.JSONArray(vocabJson)
        vocab = buildMap {
            for (i in 0 until jsonArray.length()) {
                put(i, jsonArray.getString(i))
            }
        }
        Log.i(TAG, "Vocab loaded: ${vocab.size} tokens")
    }

    /**
     * Runs ONNX inference on the float audio array and returns the decoded transcription.
     * Must be called from a coroutine — runs on Dispatchers.Default.
     */
    suspend fun transcribe(audioFloat: FloatArray): String = withContext(Dispatchers.Default) {
        // 1. Run the raw audio through our custom DSP feature extractor
        val flatMelSpectrogram = audioPreprocessor.extractLogMelSpectrogram(audioFloat)

        // 2. Calculate dynamic dimensions
        val sequenceLength = flatMelSpectrogram.size / AudioPreprocessor.N_MELS

        // Shape for audio: [batch=1, sequence_length, feature_dim=128]
        val audioShape = longArrayOf(1L, sequenceLength.toLong(), AudioPreprocessor.N_MELS.toLong())

        // Mask Data: 2D Boolean Array instead of LongBuffer -> [batch=1][sequenceLength]
        val maskData = arrayOf(BooleanArray(sequenceLength) { true })

        // 3. Create Tensors and Run Inference
        OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(flatMelSpectrogram), audioShape).use { inputTensor ->
            // Pass the 2D boolean array directly; ONNX infers type (bool) and shape
            OnnxTensor.createTensor(ortEnv, maskData).use { maskTensor ->

                val inputs = mapOf(
                    "input_features" to inputTensor,
                    "attention_mask" to maskTensor
                )

                ortSession.run(inputs).use { results ->
                    val outputName = ortSession.outputNames.iterator().next()
                    @Suppress("UNCHECKED_CAST")
                    val logits = (results[outputName].get().value as Array<Array<FloatArray>>)
                    ctcGreedyDecode(logits[0])
                }
            }
        }
    }
    /**
     * CTC Greedy Decoder for SentencePiece subword vocabulary.
     *
     * Input:  logits — raw logits or log-probs (argmax works either way)
     * Process:
     *   1. argmax across vocab at each time step → token id sequence
     *   2. Collapse consecutive duplicate ids (CTC blank/repeat removal)
     *   3. Remove blank token (BLANK_TOKEN_ID = 0)
     *   4. Convert SentencePiece piece strings → text
     *      (SentencePiece uses '▁' U+2581 as word-boundary prefix, replace with space)
     *
     * Output: Decoded transcription string
     */
    private fun ctcGreedyDecode(logits: Array<FloatArray>): String {
        // Step 1: argmax at each time step
        val tokenIds = IntArray(logits.size) { t ->
            var maxIdx = 0
            var maxVal = logits[t][0]
            for (v in 1 until logits[t].size) {
                if (logits[t][v] > maxVal) {
                    maxVal = logits[t][v]
                    maxIdx = v
                }
            }
            maxIdx
        }

        // Step 2 & 3: Collapse consecutive duplicates and remove blank token
        val collapsedIds = mutableListOf<Int>()
        var prevId = -1
        for (id in tokenIds) {
            if (id != prevId) {
                if (id != BLANK_TOKEN_ID) {
                    collapsedIds.add(id)
                }
                prevId = id
            }
        }

        // Step 4: Map ids to SentencePiece pieces and reconstruct text
        // SentencePiece uses '▁' (U+2581) as a word-start marker (equivalent to a leading space)
        return collapsedIds
            .mapNotNull { vocab[it] }
            .joinToString("") { piece ->
                piece.replace('▁', ' ')
            }
            .trim()
    }

    fun release() {
        if (::ortSession.isInitialized) ortSession.close()
        ortEnv.close()
    }
}