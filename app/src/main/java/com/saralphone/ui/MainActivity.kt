package com.saralphone.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.saralphone.agent.GeminiAgent
import com.saralphone.databinding.ActivityMainBinding
import com.saralphone.overlay.OverlayManager
import com.saralphone.service.SaralAccessibilityService
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "SaralMain"
        private const val REQ_AUDIO_PERMISSION = 1001
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var agent: GeminiAgent
    private var overlayManager: OverlayManager? = null
    private var currentIntent: JSONObject? = null
    private val actionHistory = mutableListOf<String>()
    private val MAX_AGENT_STEPS = 20
    private var speechRecognizer: SpeechRecognizer? = null
    private var isListening = false
    private var agentJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        Log.i(TAG, "onCreate")

        agent = GeminiAgent()
        setupButtons()
    }

    override fun onResume() {
        super.onResume()
        updateServiceStatus()
        Log.i(TAG, "onResume — service running: ${SaralAccessibilityService.isRunning()}")
    }

    private fun setupButtons() {
        binding.btnSpeak.visibility = android.view.View.VISIBLE
        binding.btnSpeak.setOnClickListener { onSpeakTapped() }

        binding.btnSubmit.setOnClickListener {
            val text = binding.etInput.text?.toString()?.trim()
            if (text.isNullOrEmpty()) {
                Toast.makeText(this, "कुछ लिखें!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (!SaralAccessibilityService.isRunning()) {
                Toast.makeText(this, "पहले सेवा चालू करें!", Toast.LENGTH_LONG).show()
                Log.w(TAG, "Submit blocked — accessibility service not running")
                return@setOnClickListener
            }
            Log.i(TAG, "User submitted: \"$text\"")
            processUserInput(text)
        }

        binding.btnEnableService.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            Toast.makeText(this, "सरलफ़ोन सेवा ढूंढें और चालू करें", Toast.LENGTH_LONG).show()
        }

        binding.btnHome.setOnClickListener {
            SaralAccessibilityService.instance?.pressHome()
        }

        binding.btnBack.setOnClickListener {
            SaralAccessibilityService.instance?.pressBack()
        }

        binding.btnStop.visibility = android.view.View.GONE
        binding.btnStop.setOnClickListener {
            Log.i(TAG, "User pressed STOP")
            agentJob?.cancel()
            agentJob = null
            overlayManager?.removeOverlay()
            binding.btnStop.visibility = android.view.View.GONE
            binding.btnSubmit.isEnabled = true
            binding.tvStatus.text = "🛑 रोक दिया गया"
        }
    }

    private fun onSpeakTapped() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), REQ_AUDIO_PERMISSION)
            return
        }
        if (isListening) {
            speechRecognizer?.stopListening()
            isListening = false
            binding.btnSpeak.text = "🎤 बोलें"
            return
        }
        startListening()
    }

    private fun startListening() {
        if (speechRecognizer == null) {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
            speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isListening = true
                    binding.btnSpeak.text = "🔴 सुन रहे हैं…"
                    binding.tvStatus.text = "🎤 बोलिए…"
                    Log.i(TAG, "[VOICE] Ready for speech")
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    isListening = false
                    binding.btnSpeak.text = "🎤 बोलें"
                    binding.tvStatus.text = "⏳ समझ रहे हैं…"
                    Log.i(TAG, "[VOICE] End of speech")
                }
                override fun onError(error: Int) {
                    isListening = false
                    binding.btnSpeak.text = "🎤 बोलें"
                    Log.e(TAG, "[VOICE] Error code=$error")
                    val msg = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH -> "समझ नहीं आया, फिर बोलें"
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "कुछ सुनाई नहीं दिया"
                        else -> "आवाज़ में गलती (कोड $error)"
                    }
                    binding.tvStatus.text = "⚠️ $msg"
                }
                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val text = matches?.firstOrNull() ?: ""
                    Log.i(TAG, "[VOICE] Result: \"$text\"")
                    if (text.isNotEmpty()) {
                        binding.etInput.setText(text)
                        binding.tvStatus.text = "✅ \"$text\""
                    } else {
                        binding.tvStatus.text = "⚠️ कुछ सुनाई नहीं दिया"
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!partial.isNullOrEmpty()) {
                        binding.etInput.setText(partial)
                    }
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        speechRecognizer?.startListening(intent)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_AUDIO_PERMISSION && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startListening()
        } else {
            Toast.makeText(this, "माइक की अनुमति चाहिए", Toast.LENGTH_SHORT).show()
        }
    }

    private fun processUserInput(userInput: String) {
        agentJob = lifecycleScope.launch {
            try {
                binding.btnSubmit.isEnabled = false
                binding.btnStop.visibility = android.view.View.VISIBLE
                actionHistory.clear()

                // 1. Classify intent
                Log.i(TAG, "[STEP 1] Classifying intent for: \"$userInput\"")
                binding.tvStatus.text = "🤔 समझ रहे हैं: \"$userInput\""
                val intent = agent.classifyIntent(userInput)
                currentIntent = intent
                Log.i(TAG, "[STEP 1] Intent result: $intent")

                val summary = getIntentSummary(intent, "समझ गए")
                val appName = intent.optString("app", "")
                Log.i(TAG, "[STEP 1] Summary: $summary, App: $appName")
                binding.tvStatus.text = "🎯 $summary"

                // 2. Launch the right app
                val packageName = agent.appPackages[appName]
                Log.i(TAG, "[STEP 2] App=$appName, Package=$packageName")
                if (packageName != null) {
                    binding.tvStatus.text = "📲 $appName खोल रहे हैं…"
                    val service = SaralAccessibilityService.instance
                    if (service != null) {
                        val launched = service.launchApp(packageName)
                        Log.i(TAG, "[STEP 2] launchApp($packageName) = $launched")
                        if (!launched) {
                            Log.w(TAG, "[STEP 2] launchApp failed, trying fallback via activity context")
                            launchAppFallback(packageName)
                        }
                    } else {
                        Log.w(TAG, "[STEP 2] Service null, using fallback launch")
                        launchAppFallback(packageName)
                    }
                    actionHistory.add("Launched $appName ($packageName)")
                    // Wait for the app to actually load before reading screen
                    binding.tvStatus.text = "📲 $appName लोड हो रहा है…"
                    delay(4000)
                } else {
                    Log.w(TAG, "[STEP 2] No package found for app: '$appName'")
                }

                // 3. Agentic loop — navigate autonomously until decision point
                runAgenticLoop(intent, summary)

            } catch (e: Exception) {
                Log.e(TAG, "processUserInput failed", e)
                binding.tvStatus.text = "❌ गलती: ${e.message}"
            } finally {
                binding.btnSubmit.isEnabled = true
                binding.btnStop.visibility = android.view.View.GONE
                agentJob = null
            }
        }
    }

    private suspend fun runAgenticLoop(intent: JSONObject, summary: String) {
        val service = SaralAccessibilityService.instance
        if (service == null) {
            Log.e(TAG, "[AGENT] AccessibilityService is null!")
            binding.tvStatus.text = "❌ सेवा बंद हो गई"
            return
        }

        var lastFingerprint = ""
        var unchangedCount = 0

        for (step in 1..MAX_AGENT_STEPS) {
            Log.i(TAG, "[AGENT] Step $step — waiting for content…")
            binding.tvStatus.text = "🤖 काम कर रहे हैं… (चरण $step)"

            val screenState = service.waitForContent()
            val currentFingerprint = screenState.hashCode().toString()
            Log.i(TAG, "[AGENT] Step $step screen (${screenState.length} chars):\n$screenState")

            // Stuck detection
            if (currentFingerprint == lastFingerprint) {
                unchangedCount++
                if (unchangedCount >= 3) {
                    Log.w(TAG, "[AGENT] Screen unchanged for $unchangedCount steps, breaking out")
                    binding.tvStatus.text = "⚠️ स्क्रीन नहीं बदली — आप चुनें"
                    val fallbackUi = agent.generateSimplifiedUI(intent, screenState)
                    showOverlay(fallbackUi)
                    return
                }
            } else {
                unchangedCount = 0
            }
            lastFingerprint = currentFingerprint

            if (unchangedCount > 0) {
                actionHistory.add("WARNING: Screen did NOT change after last action (unchanged $unchangedCount times)")
            }

            val decision = agent.decideNextAction(intent, screenState, actionHistory)
            val mode = decision.optString("mode", "show_ui")
            val reasoning = decision.optString("reasoning", "")
            Log.i(TAG, "[AGENT] Step $step mode=$mode reasoning=$reasoning")

            if (mode == "agent_action") {
                val action = decision.optJSONObject("action")
                if (action == null) {
                    Log.e(TAG, "[AGENT] No action in agent_action response!")
                    break
                }
                val performed = executeAction(service, action)
                actionHistory.add("Step $step: ${action.optString("type")} — $reasoning (result=$performed)")
                Log.i(TAG, "[AGENT] Step $step action done, result=$performed")

                val waitMs = when {
                    action.optString("type") == "wait" -> 3000L
                    unchangedCount > 0 -> 2500L
                    else -> 1500L
                }
                delay(waitMs)
            } else {
                // show_ui — decision point reached
                val ui = decision.optJSONObject("ui")
                if (ui != null) {
                    Log.i(TAG, "[AGENT] Decision point at step $step, showing UI: $ui")
                    showOverlay(ui)
                    binding.tvStatus.text = "✅ $summary — कोई विकल्प चुनें!"
                } else {
                    Log.e(TAG, "[AGENT] show_ui but no ui object!")
                }
                return
            }
        }

        Log.w(TAG, "[AGENT] Max steps reached, showing current screen to user")
        binding.tvStatus.text = "⚠️ ज़्यादा कदम हो गए — आप चुनें"
        val finalScreen = service.getCompactScreen()
        val fallbackUi = agent.generateSimplifiedUI(intent, finalScreen)
        showOverlay(fallbackUi)
    }

    private fun executeAction(service: SaralAccessibilityService, action: JSONObject): Boolean {
        val type = action.optString("type", "tap")
        Log.i(TAG, "[EXEC] type=$type action=$action")
        return when (type) {
            "tap" -> {
                val idx = action.optInt("element_idx", -1)
                if (idx >= 0) {
                    service.tapElement(idx)
                } else {
                    val x = action.optInt("x", 0)
                    val y = action.optInt("y", 0)
                    if (x > 0 && y > 0) service.performTap(x.toFloat(), y.toFloat()) else false
                }
            }
            "type" -> {
                val text = action.optString("text", "")
                if (text.isNotEmpty()) service.typeText(text) else false
            }
            "scroll_down" -> service.scrollDown()
            "scroll_up" -> service.scrollUp()
            "back" -> service.pressBack()
            "home" -> service.pressHome()
            "wait" -> true
            else -> false
        }
    }

    private fun launchAppFallback(packageName: String) {
        try {
            val intent = packageManager.getLaunchIntentForPackage(packageName)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
                Log.i(TAG, "Fallback launch SUCCESS for $packageName")
            } else {
                Log.e(TAG, "Fallback: No launch intent for $packageName — is it installed?")
                // Try monkey command as last resort
                try {
                    Runtime.getRuntime().exec(arrayOf("am", "start", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", packageName))
                    Log.i(TAG, "Fallback: tried am start for $packageName")
                } catch (e2: Exception) {
                    Log.e(TAG, "Fallback am start also failed", e2)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Fallback launch failed for $packageName", e)
        }
    }

    private fun showOverlay(uiJson: JSONObject) {
        val service = SaralAccessibilityService.instance ?: return

        if (overlayManager == null) {
            overlayManager = OverlayManager(service)
        }

        overlayManager?.showSimplifiedUI(
            uiJson = uiJson,
            onCardTap = { card -> handleCardTap(card) },
            onOtherInput = { text -> handleOtherInput(text) },
            onDismiss = {
                Log.i(TAG, "Overlay dismissed by user")
                overlayManager?.removeOverlay()
            }
        )
    }

    private fun handleCardTap(card: JSONObject) {
        val label = card.optString("label", "unknown")
        Log.i(TAG, "[CARD TAP] User tapped: \"$label\"")
        Log.i(TAG, "[CARD TAP] Card data: $card")

        agentJob = lifecycleScope.launch {
            overlayManager?.removeOverlay()
            // Wait for accessibility to update rootInActiveWindow after overlay removal
            delay(800)

            val service = SaralAccessibilityService.instance
            if (service == null) {
                Log.e(TAG, "[CARD TAP] Service is null!")
                return@launch
            }

            val action = card.optJSONObject("action")
            if (action == null) {
                Log.e(TAG, "[CARD TAP] No action in card!")
                return@launch
            }

            val performed = executeAction(service, action)
            Log.i(TAG, "[CARD TAP] First attempt result=$performed")

            // Retry once if tap failed (rootInActiveWindow may need more time)
            if (!performed) {
                delay(500)
                val retry = executeAction(service, action)
                Log.i(TAG, "[CARD TAP] Retry result=$retry")
                actionHistory.add("User chose: \"$label\" (result=$performed, retry=$retry)")
            } else {
                actionHistory.add("User chose: \"$label\" (result=$performed)")
            }

            delay(4000)

            // Continue agentic loop after user's choice
            val intent = currentIntent ?: return@launch
            val summary = getIntentSummary(intent)
            runAgenticLoop(intent, summary)
        }
    }

    private fun handleOtherInput(text: String) {
        Log.i(TAG, "[OTHER INPUT] User typed: \"$text\"")
        lifecycleScope.launch {
            overlayManager?.removeOverlay()
            delay(800)
            actionHistory.add("User typed custom input: \"$text\"")
            // Feed this back as a new sub-intent to the agent
            val intent = currentIntent ?: return@launch
            // Add the custom text to the intent details
            try {
                val details = intent.optJSONObject("details") ?: JSONObject()
                details.put("custom_input", text)
                intent.put("details", details)
                intent.put("user_summary", getIntentSummary(intent) + " — \"$text\"")
            } catch (e: Exception) {
                Log.w(TAG, "Failed to update intent with custom input", e)
            }
            val summary = getIntentSummary(intent)
            runAgenticLoop(intent, summary)
        }
    }

    private fun getIntentSummary(intent: JSONObject, fallback: String = ""): String {
        val userSummary = intent.optString("user_summary", "").trim()
        if (userSummary.isNotEmpty()) return userSummary
        val legacySummary = intent.optString("hindi_summary", "").trim()
        if (legacySummary.isNotEmpty()) return legacySummary
        return fallback
    }

    private fun updateServiceStatus() {
        if (SaralAccessibilityService.isRunning()) {
            binding.tvServiceStatus.text = "सेवा चालू है"
            binding.tvServiceStatus.setTextColor(0xFF81C995.toInt())
            binding.btnEnableService.alpha = 0.5f
        } else {
            binding.tvServiceStatus.text = "सेवा बंद है — कृपया चालू करें"
            binding.tvServiceStatus.setTextColor(0xFFF28B82.toInt())
            binding.btnEnableService.alpha = 1.0f
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        agentJob?.cancel()
        speechRecognizer?.destroy()
        overlayManager?.removeOverlay()
    }
}
