package com.example.localllmtest

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var btnInference: Button // Our new button
    private lateinit var tvTranscription: TextView

    private val audioCaptureManager = AudioCaptureManager()
    private lateinit var medASRManager: MedASRManager

    // LLM Manager Setup
    private val MODEL_PATH = "/data/local/tmp/llm/model.litertlm"
    private lateinit var llmManager: LocalLLMManager

    // Stores the audio text so the LLM can use it later
    private var lastTranscription: String = ""
    private val SYSTEM_PROMPT = """
        <role>
        You are a precise Medical Transcription Engine (Robo Medic). Your task is to parse noisy speech transcripts into a structured JSON array of medications.
        </role>
    
        <logic_rules>
        1. REPAIR: Phonetically correct medicine names (e.g., 'paracetam' -> 'paracetamol').
        2. EXTRACT: Pull drug name, strength (e.g., 500mg), form (e.g., tablet), dosage (e.g., 1 pill), frequency, and duration.
        3. JSON ONLY: Output a valid JSON array. No preamble, no conversational filler.
        </logic_rules>
    
        <constraints>
        - If transcript is illegible: Output exactly "what the fuck you talking about".
        - If more than 3 medications: Output exactly "too many meds. seek the lord".
        - Accuracy is critical. If unsure of a drug name, use your internal medical knowledge to find the closest match.
        </constraints>
    
        <format>
        [
          {
            "drug": "string",
            "strength": "string",
            "form": "string",
            "dosage": "string",
            "frequency": "string",
            "duration": "string"
          }
        ]
        </format>
    
        <example>
        User: "I need to take paracetam five hundred mg orally one tablet twice a day for two weeks"
        Output: [{"drug": "paracetamol", "strength": "500mg", "form": "oral", "dosage": "1 tablet", "frequency": "twice daily", "duration": "14 days"}]
        </example>
    """.trimIndent()
    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) startRecordingFlow()
        else tvTranscription.text = "Microphone permission denied."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        btnStart = findViewById(R.id.btnStart)
        btnStop = findViewById(R.id.btnStop)
        btnInference = findViewById(R.id.btnInference) // Initialize it
        tvTranscription = findViewById(R.id.tvTranscription)

        medASRManager = MedASRManager(this)
        llmManager = LocalLLMManager(modelPath = MODEL_PATH, cacheDir = cacheDir.absolutePath)

        // Load both models on startup
        lifecycleScope.launch(Dispatchers.IO) {
            medASRManager.initialize()
            llmManager.initialize()
            withContext(Dispatchers.Main) {
                tvTranscription.text = "Models ready. Press Start to record."
                btnStart.isEnabled = true
            }
        }

        btnStart.isEnabled = false

        btnStart.setOnClickListener {
            when {
                ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> startRecordingFlow()
                else -> requestPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }

        btnStop.setOnClickListener {
            audioCaptureManager.stopRecording()
            btnStop.isEnabled = false
            tvTranscription.text = "Processing Audio…"
        }

        // What happens when you click the new Inference button
        btnInference.setOnClickListener {
            if (lastTranscription.isNotBlank()) {
                runLLMInference(lastTranscription)
            }
        }
    }

    private fun startRecordingFlow() {
        // Explicitly check permission again to satisfy Android Studio's linter
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            tvTranscription.text = "Error: Microphone permission is missing."
            return
        }

        btnStart.isEnabled = false
        btnStop.isEnabled = true
        btnInference.isEnabled = false // Turn off inference while recording
        tvTranscription.text = "Recording… Speak now!"

        lifecycleScope.launch {
            // 1. Record Audio (Compiler is happy now)
            val audioFloat = audioCaptureManager.startRecording()

            // 2. Transcribe Audio
            val transcription = medASRManager.transcribe(audioFloat)

            lastTranscription = transcription // Save it!

            withContext(Dispatchers.Main) {
                tvTranscription.text = "You said: $transcription"
                btnStart.isEnabled = true
                btnInference.isEnabled = true // Light up the inference button!
            }
        }
    }

    private fun runLLMInference(transcribedText: String) {
        btnInference.isEnabled = false
        tvTranscription.append("\n\n--- Gemma Thinking ---\n")

        lifecycleScope.launch {

            // 1. Hardcode your system behavior rules here
            val systemPrompt = SYSTEM_PROMPT

            // 2. Append the transcribed string (the User Prompt)
            val combinedPrompt = "$systemPrompt\n\nUser: $transcribedText\n\nAI:"

            // 3. Send the single unified string to Gemma
            llmManager.generateResponseStream(combinedPrompt).collect { message ->
                // ... (Keep the exact same Brute Force text extraction here) ...
                val rawString = message.toString()
                val cleanText = rawString
                    .replace("Message", "").replace("contents", "")
                    .replace("Text", "").replace("text=", "")
                    .replace("[", "").replace("]", "").replace("(", "").replace(")", "")

                withContext(Dispatchers.Main) {
                    tvTranscription.append(cleanText)
                }
            }

            withContext(Dispatchers.Main) {
                btnInference.isEnabled = true
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        audioCaptureManager.stopRecording()
        medASRManager.release()
        llmManager.release()
    }
}