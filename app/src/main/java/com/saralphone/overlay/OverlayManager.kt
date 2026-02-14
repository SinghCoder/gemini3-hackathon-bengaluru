package com.saralphone.overlay

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.saralphone.R
import org.json.JSONObject
import java.util.Locale

class OverlayManager(private val context: Context) {

    companion object {
        private const val TAG = "OverlayMgr"

        // Gemini dark theme
        private const val COLOR_OVERLAY_BG = 0xFF131314.toInt()
        private const val COLOR_CARD_BG = 0xFF1E1F20.toInt()
        private const val COLOR_CARD_STROKE = 0xFF3C4043.toInt()
        private const val COLOR_TITLE = 0xFFE3E3E3.toInt()
        private const val COLOR_SUBTITLE = 0xFF9AA0A6.toInt()
        private const val COLOR_LABEL = 0xFFE3E3E3.toInt()
        private const val COLOR_SUBLABEL = 0xFF9AA0A6.toInt()
        private const val COLOR_INPUT_STROKE = 0xFF5F6368.toInt()
        private const val COLOR_HINT = 0xFF9AA0A6.toInt()
        private const val COLOR_PRIMARY = 0xFF8AB4F8.toInt()
        private const val COLOR_PRIMARY_LIGHT = 0xFF1E3A5F.toInt()
    }

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var overlayView: View? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var isListening = false

    fun showSimplifiedUI(
        uiJson: JSONObject,
        onCardTap: (JSONObject) -> Unit,
        onOtherInput: (String) -> Unit,
        onDismiss: () -> Unit
    ) {
        removeOverlay()
        val uiContext = ContextThemeWrapper(context, R.style.Theme_SaralPhone)

        val title = uiJson.optString("title", "सरलफ़ोन")
        val subtitle = uiJson.optString("subtitle", "कोई एक चुनें")
        val cards = uiJson.optJSONArray("cards") ?: return

        // Root layout with warm background gradient
        val rootLayout = LinearLayout(uiContext).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(COLOR_OVERLAY_BG, 0xFF1B1B1F.toInt())
            )
            setPadding(dp(20), dp(48), dp(20), dp(24))
        }

        // Title
        rootLayout.addView(TextView(uiContext).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            setTextColor(COLOR_TITLE)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(4))
        })

        // Subtitle
        rootLayout.addView(TextView(uiContext).apply {
            text = subtitle
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(COLOR_SUBTITLE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(20))
        })

        // Option cards
        for (i in 0 until cards.length()) {
            val card = cards.getJSONObject(i)
            val label = card.optString("label", "")
            val sublabel = card.optString("sublabel", "")

            val materialCard = MaterialCardView(uiContext).apply {
                radius = dpF(20f)
                cardElevation = dpF(4f)
                setCardBackgroundColor(COLOR_CARD_BG)
                strokeColor = COLOR_CARD_STROKE
                strokeWidth = dp(1)
                isClickable = true
                isFocusable = true
                setRippleColorResource(android.R.color.transparent)
                rippleColor = android.content.res.ColorStateList.valueOf(COLOR_PRIMARY_LIGHT)

                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.setMargins(0, 0, 0, dp(12))
                layoutParams = lp

                setOnClickListener { onCardTap(card) }
            }

            val cardContent = LinearLayout(uiContext).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(16), dp(20), dp(16))
            }

            cardContent.addView(TextView(uiContext).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                setTextColor(COLOR_LABEL)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            })

            if (sublabel.isNotEmpty()) {
                cardContent.addView(TextView(uiContext).apply {
                    text = sublabel
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTextColor(COLOR_SUBLABEL)
                    setPadding(0, dp(4), 0, 0)
                })
            }

            materialCard.addView(cardContent)
            rootLayout.addView(materialCard)
        }

        // "Other" input section label
        rootLayout.addView(TextView(uiContext).apply {
            text = "या अपनी पसंद लिखें"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(COLOR_SUBTITLE)
            setPadding(0, dp(12), 0, dp(8))
        })

        // Input row: EditText + Mic button
        val inputRow = LinearLayout(uiContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.setMargins(0, 0, 0, dp(8))
            layoutParams = lp
        }

        val otherInput = EditText(uiContext).apply {
            hint = "यहाँ लिखें…"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(COLOR_LABEL)
            setHintTextColor(COLOR_HINT)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpF(20f)
                setColor(0xFF282A2C.toInt())
                setStroke(dp(1), COLOR_INPUT_STROKE)
            }
            setPadding(dp(16), dp(12), dp(16), dp(12))
            val lp = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
            layoutParams = lp
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }
        inputRow.addView(otherInput)

        // Mic button
        val micButton = MaterialButton(uiContext).apply {
            text = "🎤"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            insetTop = 0
            insetBottom = 0
            cornerRadius = dp(20)
            setBackgroundColor(COLOR_PRIMARY_LIGHT)
            setTextColor(COLOR_PRIMARY)
            strokeColor = android.content.res.ColorStateList.valueOf(COLOR_PRIMARY)
            strokeWidth = dp(1)
            rippleColor = android.content.res.ColorStateList.valueOf(COLOR_CARD_STROKE)
            val lp = LinearLayout.LayoutParams(
                dp(56),
                dp(48)
            )
            lp.setMargins(dp(8), 0, 0, 0)
            layoutParams = lp
            setPadding(0, 0, 0, 0)

            setOnClickListener {
                handleMicTap(otherInput, this)
            }
        }
        inputRow.addView(micButton)

        rootLayout.addView(inputRow)

        // Send button
        rootLayout.addView(MaterialButton(uiContext).apply {
            text = "भेजें"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            cornerRadius = dp(20)
            setBackgroundColor(COLOR_PRIMARY)
            setTextColor(Color.WHITE)
            rippleColor = android.content.res.ColorStateList.valueOf(0xFF4285F4.toInt())
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.setMargins(0, 0, 0, dp(8))
            layoutParams = lp

            setOnClickListener {
                val text = otherInput.text?.toString()?.trim() ?: ""
                if (text.isNotEmpty()) {
                    onOtherInput(text)
                }
            }
        })

        // Dismiss button (outlined style)
        rootLayout.addView(MaterialButton(uiContext).apply {
            text = "बंद करें"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            cornerRadius = dp(20)
            setBackgroundColor(0xFF282A2C.toInt())
            setTextColor(0xFF9AA0A6.toInt())
            strokeColor = android.content.res.ColorStateList.valueOf(COLOR_INPUT_STROKE)
            strokeWidth = dp(1)
            rippleColor = android.content.res.ColorStateList.valueOf(COLOR_PRIMARY_LIGHT)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.setMargins(0, dp(4), 0, 0)
            layoutParams = lp

            setOnClickListener { onDismiss() }
        })

        val scrollView = ScrollView(uiContext).apply {
            addView(rootLayout)
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.TOP or Gravity.START

        try {
            windowManager.addView(scrollView, params)
            overlayView = scrollView
            Log.i(TAG, "Overlay shown with ${cards.length()} cards")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to show overlay", e)
        }
    }

    private fun handleMicTap(editText: EditText, micButton: MaterialButton) {
        if (isListening) {
            speechRecognizer?.stopListening()
            isListening = false
            micButton.text = "🎤"
            return
        }

        if (speechRecognizer == null) {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context)
            speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isListening = true
                    micButton.text = "🔴"
                    Log.i(TAG, "[OVERLAY VOICE] Ready for speech")
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    isListening = false
                    micButton.text = "🎤"
                    Log.i(TAG, "[OVERLAY VOICE] End of speech")
                }
                override fun onError(error: Int) {
                    isListening = false
                    micButton.text = "🎤"
                    Log.e(TAG, "[OVERLAY VOICE] Error code=$error")
                }
                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val text = matches?.firstOrNull() ?: ""
                    Log.i(TAG, "[OVERLAY VOICE] Result: \"$text\"")
                    if (text.isNotEmpty()) {
                        editText.setText(text)
                        editText.setSelection(text.length)
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!partial.isNullOrEmpty()) {
                        editText.setText(partial)
                        editText.setSelection(partial.length)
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

        try {
            speechRecognizer?.startListening(intent)
        } catch (e: Exception) {
            Log.e(TAG, "[OVERLAY VOICE] Failed to start listening", e)
        }
    }

    fun removeOverlay() {
        overlayView?.let {
            try {
                windowManager.removeView(it)
            } catch (e: Exception) {
                Log.w(TAG, "Error removing overlay", e)
            }
            overlayView = null
        }
        speechRecognizer?.destroy()
        speechRecognizer = null
        isListening = false
    }

    fun isShowing(): Boolean = overlayView != null

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()
    }

    private fun dpF(value: Float): Float {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics
        )
    }
}
