package com.example.localllmtest

import android.util.Log
import com.google.ai.edge.litertlm.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.withContext

class LocalLLMManager(
    private val modelPath: String,
    private val cacheDir: String,
) {
    private var engine: Engine? = null

    companion object {
        private const val TAG = "LocalLLMManager"
    }

    suspend fun initialize(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val config = EngineConfig(
                modelPath = modelPath,
                backend   = Backend.GPU(),
                cacheDir  = cacheDir,
            )
            engine = Engine(config).apply { initialize() }
            Log.i(TAG, "Engine initialized successfully")
        }.map { Unit }
    }

    /**
     * CRITICAL FIX: Wrapped in flow { } with finally block to prevent
     * Native Conversation memory leaks during cancellation or rotation.
     */
//    fun generateResponseStream(prompt: String): Flow<Message> {
//        val eng = engine ?: throw IllegalStateException("Engine not initialized.")
//
//        return flow {
//            val conversation = eng.createConversation()
//            try {
//                conversation.sendMessageAsync(prompt).collect { emit(it) }
//            } finally {
//                conversation.close() // runs on cancellation AND normal completion
//            }
//        }.flowOn(Dispatchers.Default)
//    }
    fun generateResponseStream(prompt: String): Flow<Message> {
        val eng = engine ?: throw IllegalStateException("Engine not initialized.")

        return flow {
            val conversation = eng.createConversation()
            try {
                // We collect the stream and emit each message
                conversation.sendMessageAsync(prompt).collect { emit(it) }
            } finally {
                // Claude's critical resource cleanup
                conversation.close()
                Log.d(TAG, "Conversation handle closed safely.")
            }
        }.catch { e ->
            // --- START OF CLAUDE'S TRIAGE LOGIC ---
            when {
                e is LiteRtLmJniException && e.message?.contains("allocation", ignoreCase = true) == true -> {
                    Log.e(TAG, "OOM on GPU — consider Backend.CPU() fallback")
                    // Note: We don't emit a fake Message here yet to avoid 'Message.model' unresolved errors
                }
                e is LiteRtLmJniException && e.message?.contains("not found", ignoreCase = true) == true -> {
                    Log.e(TAG, "Model file missing at $modelPath")
                }
                e is LiteRtLmJniException -> {
                    Log.e(TAG, "JNI inference error: ${e.message}")
                    throw e
                }
                else -> throw e
            }
            // --- END OF CLAUDE'S TRIAGE LOGIC ---
        }.flowOn(Dispatchers.Default)
    }

    fun release() {
        engine?.close()
        engine = null
    }
}