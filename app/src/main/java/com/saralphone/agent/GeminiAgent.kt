package com.saralphone.agent

import android.util.Base64
import android.util.Log
import com.saralphone.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

class GeminiAgent {

    companion object {
        private const val TAG = "GeminiAgent"
        private const val BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"
        private const val MODEL = "gemini-2.5-flash"
        private const val TTS_MODEL = "gemini-2.5-flash-preview-tts"
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val apiKey = BuildConfig.GEMINI_API_KEY

    val appPackages = mapOf(
        "swiggy" to "in.swiggy.android",
        "zomato" to "com.application.zomato",
        "ola" to "com.olacabs.customer",
        "uber" to "com.ubercab",
        "gpay" to "com.google.android.apps.nbu.paisa.user",
        "phonepe" to "com.phonepe.app",
        "whatsapp" to "com.whatsapp",
        "blinkit" to "com.grofers.customerapp",
        "maps" to "com.google.android.apps.maps",
        "chrome" to "com.android.chrome",
        "settings" to "com.android.settings",
        "phone" to "com.google.android.dialer",
        "messages" to "com.google.android.apps.messaging"
    )

    // --- Speech-to-Text using Gemini ---

    suspend fun transcribeAudio(audioBytes: ByteArray, mimeType: String = "audio/wav"): String = withContext(Dispatchers.IO) {
        val base64Audio = Base64.encodeToString(audioBytes, Base64.NO_WRAP)

        val requestBody = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("parts", JSONArray().apply {
                    put(JSONObject().put("text", "Transcribe this audio exactly as spoken. Preserve the original language/script. Return ONLY the transcribed text, nothing else."))
                    put(JSONObject().apply {
                        put("inline_data", JSONObject().apply {
                            put("mime_type", mimeType)
                            put("data", base64Audio)
                        })
                    })
                })
            }))
        }

        val response = callGeminiRaw(MODEL, requestBody)
        extractTextFromResponse(response)
    }

    // --- Text-to-Speech using Gemini ---

    suspend fun textToSpeech(text: String): ByteArray? = withContext(Dispatchers.IO) {
        val requestBody = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", text)))
            }))
            put("generationConfig", JSONObject().apply {
                put("responseModalities", JSONArray().put("AUDIO"))
                put("speechConfig", JSONObject().apply {
                    put("voiceConfig", JSONObject().apply {
                        put("prebuiltVoiceConfig", JSONObject().apply {
                            put("voiceName", "Kore")
                        })
                    })
                })
            })
        }

        try {
            val responseStr = callGeminiRaw(TTS_MODEL, requestBody)
            val responseJson = JSONObject(responseStr)
            val audioData = responseJson
                .getJSONArray("candidates")
                .getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
                .getJSONObject(0)
                .getJSONObject("inlineData")
                .getString("data")
            Base64.decode(audioData, Base64.DEFAULT)
        } catch (e: Exception) {
            Log.e(TAG, "TTS failed", e)
            null
        }
    }

    // --- Intent Classification ---

    suspend fun classifyIntent(userInput: String): JSONObject = withContext(Dispatchers.IO) {
        val localeTag = Locale.getDefault().toLanguageTag()
        val prompt = """You are an intent classifier for SaralPhone, a multilingual phone assistant for elderly users.

The user can speak in any language. Classify their intent and determine which app to use.
Use the same language as the user for user-facing summary text.

USER INPUT: "$userInput"
SYSTEM LOCALE: "$localeTag"

Respond in JSON:
{
  "intent": "food_order" | "cab_booking" | "send_money" | "call_contact" | "open_app" | "general",
  "app": "swiggy" | "zomato" | "ola" | "uber" | "gpay" | "phonepe" | "whatsapp" | "blinkit" | "maps" | "chrome" | "settings" | "phone" | "messages" | null,
  "details": {
    "food_type": null,
    "destination": null,
    "contact_name": null,
    "search_query": null
  },
  "user_summary": "A one-line summary in the user's language"
}

IMPORTANT: Respond with ONLY valid JSON, no markdown, no explanation."""

        val response = callGemini(prompt)
        parseJsonResponse(response)
    }

    // --- Generative UI ---

    suspend fun generateSimplifiedUI(intent: JSONObject, screenState: String): JSONObject = withContext(Dispatchers.IO) {
        val localeTag = Locale.getDefault().toLanguageTag()
        val prompt = """You are SaralPhone, a simplified multilingual phone assistant for elderly users.

You are looking at the screen of an Android app. Generate a SIMPLIFIED UI overlay with 2-5 big, clear options in the user's preferred language.

USER'S INTENT: ${intent.optString("intent", "general")}
INTENT DETAILS: ${intent.optJSONObject("details") ?: "{}"}
USER SUMMARY: ${intentSummary(intent)}
SYSTEM LOCALE: "$localeTag"

CURRENT SCREEN STATE:
$screenState

Rules:
1. MAX 5 options. Fewer is better.
2. Each option must map to a REAL element on screen (use the [idx] numbers).
3. Labels MUST be in the user's language (or system locale if unknown), large and clear.
4. Add emoji for visual clarity.
5. If the user asked for something specific (e.g., "pizza"), find relevant items on screen.
6. If nothing relevant is on screen yet, provide navigation actions (search, scroll, tap a category).
7. Always include a "go back" option in the same user language.

Respond in JSON:
{
  "title": "User-language title with emoji",
  "subtitle": "Brief instruction in user's language",
  "cards": [
    {
      "label": "User-language label with emoji",
      "sublabel": "User-language sublabel",
      "action": {
        "type": "tap" | "scroll_down" | "scroll_up" | "type" | "back" | "home",
        "element_idx": 5,
        "text": null
      }
    }
  ],
  "status": "navigating" | "ready_to_act" | "confirmation" | "done" | "error",
  "next_hint": "What will happen next, in user's language"
}

IMPORTANT: Respond with ONLY valid JSON, no markdown, no explanation."""

        val response = callGemini(prompt)
        parseJsonResponse(response)
    }

    // --- Agentic Loop: decide what to do next ---

    suspend fun decideNextAction(intent: JSONObject, screenState: String, actionHistory: List<String>): JSONObject = withContext(Dispatchers.IO) {
        val historyStr = if (actionHistory.isEmpty()) "None yet" else actionHistory.takeLast(10).joinToString("\n")
        val localeTag = Locale.getDefault().toLanguageTag()

        val prompt = """You are SaralPhone, an AI agent that autonomously navigates Android apps for elderly users in their preferred language.

You are controlling the phone to fulfill the user's request. You must decide: should you perform an action yourself (autonomous), or do you need to show the user a choice (decision point)?

USER'S INTENT: ${intent.optString("intent", "general")}
INTENT DETAILS: ${intent.optJSONObject("details") ?: "{}"}
USER WANTS: ${intentSummary(intent)}
SYSTEM LOCALE: "$localeTag"

PREVIOUS ACTIONS TAKEN:
$historyStr

CURRENT SCREEN STATE:
$screenState

APP-SPECIFIC NAVIGATION PLAYBOOK (follow these steps in order):

FOR ZOMATO (com.application.zomato) — food ordering:
  Step 1: Find and tap the search icon/bar (look for elements with "search" in id/text/desc, or any EditText/input field).
  Step 2: Type the food name (e.g., "pizza") in the search field. MAke sure this name is ALWAYS in ENGLISH, even if user is talking in other language.
  Step 3: Tap the search button or a search result suggestion.
  Step 4: Scroll if needed to see multiple restaurants or dish options.
  
  General Instruction: after adding an item, don't keep adding it repeatedly, just select Add item and then move to cart.
  VERY IMPORTANT: Do not ask too many options. Highly rated options should be good to go.

FOR OLA (com.olacabs.customer) — cab booking:
  Step 1: On the home screen, look for "Where to?" or destination input field or any clickable search-like element.
  Step 2: Tap it to open the destination search.
  Step 3: If the user mentioned a destination, type it. Otherwise show_ui asking user where they want to go.
  Step 4: After typing, wait for suggestions to load, then show the user location choices via "show_ui".

FOR UBER (com.ubercab) — cab booking:
  Same as Ola: find "Where to?" → tap → type destination → show suggestions.

GENERAL RULES:
1. NEVER show "show_ui" on an app's HOME SCREEN. Always navigate/search first.
2. If you can make progress without user input (tapping, typing, scrolling, dismissing popups), return "agent_action".
3. Only return "show_ui" when user must make a MEANINGFUL choice from SEARCH RESULTS (not home screen content).
4. If loading/splash screen with no elements, return "agent_action" with type "wait".
5. If you see popups, permission dialogs, location prompts — dismiss them yourself.
6. NEVER ask the user to scroll — do it yourself.
7. After typing in search, tap the search button or press enter.
8. Maximum 20 autonomous steps.
9. If action history says "Screen did NOT change", try a DIFFERENT action — different element, coordinates, or scroll.
10. The "favourite_ryl_root_layout" elements on Swiggy are favourites/recommendations, NOT search results. Do not show them to user.

SCROLLING TO GATHER OPTIONS (IMPORTANT):
11. When search results load (restaurants, dishes, products, cab options), do NOT immediately show_ui with just the first few visible results.
12. First, scroll_down 2-3 times to see more options. After each scroll, remember what you saw.
13. Only after you have seen at least 8-10 options (or scrolled 3 times), THEN show_ui with the BEST 5 options from ALL the results you've seen across scrolls.
14. When showing restaurant/dish choices, include useful details in sublabel: price, rating, delivery time, distance — whatever is visible on screen.
15. Similarly for dishes within a restaurant: scroll to see the full menu section before showing pizza/food choices to the user.
16. For cab booking: after destination is selected, scroll to see all ride options (auto, mini, sedan, SUV) before showing choices.
17. Any user-facing UI text (title/subtitle/cards/next_hint) must be in the user's language or system locale.

Respond in JSON:

For autonomous action:
{
  "mode": "agent_action",
  "action": {
    "type": "tap" | "type" | "scroll_down" | "scroll_up" | "back" | "home" | "wait",
    "element_idx": 5,
    "text": "pizza",
    "x": 0,
    "y": 0
  },
  "reasoning": "Brief English explanation of why this action"
}

For showing UI to user:
{
  "mode": "show_ui",
  "ui": {
    "title": "User-language title with emoji",
    "subtitle": "Brief user-language instruction",
    "cards": [
      {
        "label": "User-language label with emoji",
        "sublabel": "User-language details (price, rating, etc.)",
        "action": {
          "type": "tap",
          "element_idx": 5
        }
      }
    ],
    "status": "navigating" | "ready_to_act" | "confirmation" | "done",
    "next_hint": "User-language hint"
  },
  "reasoning": "Brief English explanation"
}

IMPORTANT: Respond with ONLY valid JSON, no markdown, no explanation."""

        val response = callGemini(prompt)
        parseJsonResponse(response)
    }

    // --- Helpers ---

    private fun intentSummary(intent: JSONObject): String {
        val userSummary = intent.optString("user_summary", "").trim()
        if (userSummary.isNotEmpty()) return userSummary
        return intent.optString("hindi_summary", "").trim()
    }

    private fun callGemini(prompt: String): String {
        val requestBody = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", prompt)))
            }))
        }
        return callGeminiRaw(MODEL, requestBody)
    }

    private fun callGeminiRaw(model: String, body: JSONObject): String {
        val url = "$BASE_URL/$model:generateContent?key=$apiKey"
        Log.i(TAG, "API call to $model (${body.toString().length} chars)")
        val startTime = System.currentTimeMillis()

        val request = Request.Builder()
            .url(url)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()

        val response = client.newCall(request).execute()
        val responseBody = response.body?.string() ?: throw Exception("Empty response")
        val elapsed = System.currentTimeMillis() - startTime

        if (!response.isSuccessful) {
            Log.e(TAG, "Gemini API error (${elapsed}ms): code=${response.code} body=$responseBody")
            throw Exception("Gemini API error ${response.code}: $responseBody")
        }

        Log.i(TAG, "API response OK (${elapsed}ms, ${responseBody.length} chars)")
        return responseBody
    }

    private fun extractTextFromResponse(rawResponse: String): String {
        val json = JSONObject(rawResponse)
        if (!json.has("candidates")) {
            throw Exception("Unexpected Gemini response: $rawResponse")
        }
        return json.getJSONArray("candidates")
            .getJSONObject(0)
            .getJSONObject("content")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
            .trim()
    }

    private fun parseJsonResponse(text: String): JSONObject {
        var cleaned = extractTextFromResponse(text) // If raw response
            .let { t ->
                when {
                    t.contains("```json") -> t.split("```json")[1].split("```")[0]
                    t.contains("```") -> t.split("```")[1].split("```")[0]
                    else -> t
                }
            }.trim()
        return JSONObject(cleaned)
    }

}
