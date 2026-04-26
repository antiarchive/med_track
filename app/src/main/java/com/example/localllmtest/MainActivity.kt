package com.example.localllmtest

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.TableRow
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.lifecycleScope
import com.example.localllmtest.databinding.ActivityMainBinding
import com.google.ai.edge.litertlm.Content
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val audioCaptureManager = AudioCaptureManager()
    private lateinit var medASRManager: MedASRManager
    private lateinit var llmManager: LocalLLMManager

    private val MODEL_PATH = "/data/local/tmp/llm/model.litertlm"

    private val SYSTEM_PROMPT = """
        <role>
        You are a precise Medical Transcription Engine (Robo Medic). Your task is to parse noisy speech transcripts into a structured JSON array of medications.
        </role>
        
        <logic_rules>
        1. REPAIR (CRITICAL): Fix phonetic misspellings and ASR transcription errors using your internal medical dictionary. Map broken or sound-alike words to actual pharmacological names. Examples: "tide an all" -> "Tylenol", "para seat a mole" -> "paracetamol", "i view pro fan" -> "ibuprofen". Always output the canonical, correctly spelled medical name.
        2. JSON ONLY: Output a valid JSON array. No preamble, no markdown, no explanation.
        3. DEFAULTS: Fill every parameter. If "drug", "strength", or "frequency" is unknown, use "NAN". If "form" is unknown, use the most common form for the drug. If "dosage" is unknown, default to "1". If "duration" is unknown, default to "1 DAY".
        4. STRICT FORMATTING: Output ONLY the JSON array. Do not wrap in code blocks or add any text before or after.
        5. SYNTAX: Do not ever skip quotation marks, brackets, or commas for the JSON output. Missing syntax will break the application logic. Ensure the array is properly closed with }] at the end.
        </logic_rules>
        
        <format>
        [{"drug": "string", "strength": "string", "form": "string", "dosage": "string", "frequency": "string", "duration": "string"}]
        </format>
    """.trimIndent()

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (!isGranted) binding.tvDisplay.text = "Microphone permission denied."
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        medASRManager = MedASRManager(this)
        llmManager = LocalLLMManager(modelPath = MODEL_PATH, cacheDir = cacheDir.absolutePath)

        lifecycleScope.launch(Dispatchers.IO) {
            medASRManager.initialize()
            llmManager.initialize()
            withContext(Dispatchers.Main) {
                binding.tvDisplay.text = "Hold button to record"
            }
        }

        binding.btnRecord.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                        != PackageManager.PERMISSION_GRANTED
                    ) {
                        requestPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    } else {
                        handleStartRecording()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handleStopRecording()
                    true
                }
                else -> false
            }
        }
    }

    private fun handleStartRecording() {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) return

        binding.btnRecord.setBackgroundResource(R.drawable.circle_button_red)
        binding.medTable.visibility = View.GONE
        binding.tvDisplay.visibility = View.VISIBLE
        binding.tvDisplay.text = "Listening..."
        lifecycleScope.launch { audioCaptureManager.startRecording() }
    }

    private fun handleStopRecording() {
        binding.btnRecord.setBackgroundResource(R.drawable.circle_button_white)
        val audioFloat = audioCaptureManager.stopRecording()
        binding.tvDisplay.text = "Transcribing..."

        lifecycleScope.launch {
            val transcription = medASRManager.transcribe(audioFloat)
            withContext(Dispatchers.Main) {
                binding.tvDisplay.text = "You said: $transcription"
            }
            if (transcription.trim().split("\\s+".toRegex()).size >= 3) {
                runLLMInference(transcription)
            }
        }
    }

    private fun runLLMInference(transcribedText: String) {
        val fullResponseBuilder = StringBuilder()

        lifecycleScope.launch {
            withContext(Dispatchers.Main) {
                binding.tvDisplay.visibility = View.VISIBLE
                binding.tvDisplay.text = "Generating..."
                binding.medTable.visibility = View.GONE
            }

            try {
                val combinedPrompt = "$SYSTEM_PROMPT\n\nUser: $transcribedText\n\nOutput:"

                llmManager.generateResponseStream(combinedPrompt).collect { message ->
                    var chunk = message.toString()

                    if (chunk.contains("text=")) {
                        chunk = chunk.substringAfter("text=").substringBeforeLast(")")
                    }

                    chunk = chunk.removeSuffix("]").removeSuffix(")")

                    // THE CRASH FIX: Ensure chunk is at least 2 characters before substring
                    if (chunk.length >= 2 && chunk.startsWith("\"") && chunk.endsWith("\"")) {
                        chunk = chunk.substring(1, chunk.length - 1)
                    } else if (chunk == "\"") {
                        chunk = "" // Ignore single stray quotes
                    }

                    chunk = chunk.replace("\\n", "\n").replace("\\\"", "\"")

                    fullResponseBuilder.append(chunk)
                }

                val rawResult = fullResponseBuilder.toString().trim()
                Log.d("LLM_RAW", "Full LLM output: $rawResult")

                withContext(Dispatchers.Main) {
                    populateTable(rawResult)
                }

            } catch (e: Exception) {
                Log.e("LLM_ERROR", "Inference failed", e)
                withContext(Dispatchers.Main) {
                    binding.tvDisplay.text = "Error: ${e.message}"
                }
            }
        }
    }

    private fun populateTable(rawLlmOutput: String) {
        runOnUiThread {
            // 1. Setup Table UI
            binding.medTable.removeAllViews()
            binding.medTable.visibility = View.VISIBLE
            binding.tvDisplay.visibility = View.GONE

            // 2. Add Header
            val header = TableRow(this).apply {
                setBackgroundColor(Color.parseColor("#222222"))
            }
            arrayOf("DRUG", "STR", "FORM", "DOSE", "FREQ", "DUR").forEach { col ->
                header.addView(createTableText(col, isHeader = true))
            }
            binding.medTable.addView(header)

            // 3. Bulletproof Regex Extractor
            // Splits the raw text by "{" to handle multiple medications easily
            val blocks = rawLlmOutput.split("{")
            var addedRows = 0

            for (block in blocks) {
                // Skip empty chunks or conversational junk
                if (!block.contains("\"drug\"")) continue

                val row = TableRow(this)
                val keys = arrayOf("drug", "strength", "form", "dosage", "frequency", "duration")

                keys.forEach { key ->
                    // This regex finds the key and grabs the value next to it,
                    // even if the closing quotes, commas, or brackets are missing.
                    val regex = "\"$key\"\\s*:\\s*\"?([^\"\\,\\}\\]]+)".toRegex()
                    val match = regex.find(block)
                    val value = match?.groupValues?.get(1)?.trim() ?: "nan"

                    row.addView(createTableText(value, isHeader = false))
                }
                binding.medTable.addView(row)
                addedRows++
            }

            // 4. Failsafe
            if (addedRows == 0) {
                binding.tvDisplay.visibility = View.VISIBLE
                binding.tvDisplay.text = "Raw LLM Output:\n$rawLlmOutput"
                binding.medTable.visibility = View.GONE
            }
        }
    }

    private fun createTableText(text: String, isHeader: Boolean): TextView {
        return TextView(this).apply {
            this.text = text.uppercase()
            this.setTextColor(if (isHeader) Color.GRAY else Color.WHITE)
            this.textSize = if (isHeader) 10f else 11f
            this.gravity = Gravity.CENTER
            this.setPadding(8, 16, 8, 16)
            try {
                this.typeface = ResourcesCompat.getFont(this@MainActivity, R.font.helvetica)
            } catch (e: Exception) { }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        audioCaptureManager.stopRecording()
        medASRManager.release()
        llmManager.release()
    }
}