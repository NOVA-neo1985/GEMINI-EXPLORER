package com.gemini.explorer.network

import android.util.Base64
import com.gemini.explorer.data.GeminiModel
import com.gemini.explorer.data.LabOutcome
import com.gemini.explorer.data.LabStep
import com.gemini.explorer.data.StepStatus
import com.gemini.explorer.util.Wav
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/**
 * HTTP-based testers (embedding, tools, audio, video). Every call goes to the official Gemini API with the key
 * in the x-goog-api-key header. Nothing here logs keys or request bodies.
 */
class LabTester(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .callTimeout(150, TimeUnit.SECONDS)
        .build()
) {

    private class Reply(val code: Int, val body: String) {
        val ok: Boolean get() = code in 200..299
    }

    private class Speech(val pcm: ByteArray, val rate: Int)

    private class SpeechResult(val speech: Speech?, val error: String?)

    // ------------------------------------------------------------------ EMBEDDING

    suspend fun embedding(apiKey: String, model: GeminiModel, report: (LabStep) -> Unit): LabOutcome = guarded {
        val texts = listOf(
            "The cat sat on the mat.",
            "A kitten is resting on the rug.",
            "Quarterly revenue grew by twelve percent."
        )
        val vectors = ArrayList<DoubleArray>()
        for ((i, text) in texts.withIndex()) {
            report(LabStep("Embedding sentence ${i + 1} of 3…"))
            val body = JSONObject()
                .put("model", model.name)
                .put("content", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", text))))
            val reply = postRetry(apiKey, "$BASE/${model.name}:embedContent", body)
            if (!reply.ok) {
                report(LabStep(errorText(reply), StepStatus.FAIL))
                return@guarded LabOutcome(false, "The embedding request failed.")
            }
            val values = JSONObject(reply.body).optJSONObject("embedding")?.optJSONArray("values")
            if (values == null || values.length() == 0) {
                report(LabStep("The model returned no vector.", StepStatus.FAIL))
                return@guarded LabOutcome(false, "No embedding came back.")
            }
            vectors.add(DoubleArray(values.length()) { values.getDouble(it) })
        }
        val dims = vectors[0].size
        if (vectors.any { it.size != dims }) {
            report(LabStep("Vector sizes were inconsistent.", StepStatus.FAIL))
            return@guarded LabOutcome(false, "Inconsistent vector sizes.")
        }
        report(LabStep("Got 3 vectors with $dims dimensions each.", StepStatus.PASS))
        val similar = cosine(vectors[0], vectors[1])
        val unrelated = cosine(vectors[0], vectors[2])
        report(LabStep("Similarity, cat vs kitten sentence: ${f3(similar)}"))
        report(LabStep("Similarity, cat vs revenue sentence: ${f3(unrelated)}"))
        if (similar > unrelated) {
            report(LabStep("Similar sentences scored higher than the unrelated one.", StepStatus.PASS))
            LabOutcome(true, "Embeddings work ($dims dimensions).")
        } else {
            report(LabStep("The unrelated sentence scored as high or higher.", StepStatus.FAIL))
            LabOutcome(false, "Vectors came back, but the similarity check did not behave as expected.")
        }
    }

    // ------------------------------------------------------------------ TOOLS

    suspend fun tools(apiKey: String, model: GeminiModel, report: (LabStep) -> Unit): LabOutcome = guarded {
        val url = "$BASE/${model.name}:generateContent"
        val tool = JSONObject().put(
            "functionDeclarations",
            JSONArray().put(
                JSONObject()
                    .put("name", "get_weather")
                    .put("description", "Gets the current weather for a city.")
                    .put(
                        "parameters",
                        JSONObject()
                            .put("type", "OBJECT")
                            .put(
                                "properties",
                                JSONObject().put(
                                    "city",
                                    JSONObject().put("type", "STRING").put("description", "The city name, for example Paris")
                                )
                            )
                            .put("required", JSONArray().put("city"))
                    )
            )
        )
        val userTurn = JSONObject().put("role", "user").put(
            "parts",
            JSONArray().put(JSONObject().put("text", "What is the weather in Paris right now? Use the get_weather tool."))
        )
var modelTurn: JSONObject? = null
        var call: JSONObject? = null
        for (mode in listOf("AUTO", "ANY")) {
            report(LabStep("Asking with function-calling mode $mode…"))
            val body = JSONObject()
                .put("contents", JSONArray().put(userTurn))
                .put("tools", JSONArray().put(tool))
            if (mode == "ANY") {
                body.put(
                    "toolConfig",
                    JSONObject().put(
                        "functionCallingConfig",
                        JSONObject().put("mode", "ANY").put("allowedFunctionNames", JSONArray().put("get_weather"))
                    )
                )
            }
            val reply = postRetry(apiKey, url, body)
            if (!reply.ok) {
                report(LabStep(errorText(reply), StepStatus.FAIL))
                return@guarded LabOutcome(false, "The model rejected the tool request.")
            }
            val content = firstContent(reply.body)
            val found = findFunctionCall(content?.optJSONArray("parts"))
            if (content != null && found != null) {
                modelTurn = content
                call = found
                report(LabStep("The model called a function in $mode mode.", StepStatus.PASS))
                break
            }
            report(LabStep("No function call in $mode mode."))
        }
        val mt = modelTurn ?: return@guarded LabOutcome(false, "The model never called the function.")
        val fc = call ?: return@guarded LabOutcome(false, "The model never called the function.")

        val city = fc.optJSONObject("args")?.optString("city").orEmpty()
        report(LabStep("Call: ${fc.optString("name")}(city=\"$city\")", StepStatus.PASS))
        if (city.contains("paris", ignoreCase = true)) {
            report(LabStep("The city argument is correct.", StepStatus.PASS))
        } else {
            report(LabStep("The city argument was not Paris."))
        }

        val functionResponse = JSONObject()
            .put("name", fc.optString("name"))
            .put("response", JSONObject().put("temperature_c", 18).put("condition", "Partly cloudy"))
        val callId = fc.optString("id")
        if (callId.isNotBlank()) functionResponse.put("id", callId)

        report(LabStep("Sending the function result back…"))
        val followUp = JSONObject()
            .put(
                "contents",
                JSONArray()
                    .put(userTurn)
                    .put(mt)
                    .put(
                        JSONObject().put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("functionResponse", functionResponse)))
                    )
            )
            .put("tools", JSONArray().put(tool))
        val reply = postRetry(apiKey, url, followUp)
        if (!reply.ok) {
            report(LabStep(errorText(reply), StepStatus.FAIL))
            return@guarded LabOutcome(false, "The model called the tool but failed on the follow-up.")
        }
        val answer = textOf(firstContent(reply.body)).trim()
        if (answer.isBlank()) {
            report(LabStep("The final answer was empty.", StepStatus.FAIL))
            return@guarded LabOutcome(false, "No final answer after the tool result.")
        }
        report(LabStep("Final answer: ${answer.take(200)}", StepStatus.PASS))
        LabOutcome(true, "Function calling works.")
    }

    // ------------------------------------------------------------------ AUDIO

    suspend fun audio(
        apiKey: String,
        model: GeminiModel,
        allModels: List<GeminiModel>,
        report: (LabStep) -> Unit,
        onSpeech: (ByteArray, Int) -> Unit
    ): LabOutcome = guarded {
        if (model.id.contains("tts", ignoreCase = true)) {
            report(LabStep("Asking ${model.title} to speak a sentence…"))
            val res = synthesize(apiKey, model, "Say cheerfully: Hello from Gemini Explorer. The audio test worked!")
            val speech = res.speech
            if (speech == null) {
                report(LabStep(res.error ?: "No audio came back.", StepStatus.FAIL))
                LabOutcome(false, "The speech model did not return audio.")
            } else {
                val seconds = speech.pcm.size / (2.0 * speech.rate)
                report(LabStep("Received ${speech.pcm.size / 1024} KB of audio (${f1(seconds)} s at ${speech.rate} Hz). Playing it now.", StepStatus.PASS))
                onSpeech(speech.pcm, speech.rate)
                LabOutcome(true, "Speech output works. You should hear it.")
            }
        } else {
            audioUnderstand(apiKey, model, allModels, report)
        }
    }

    private suspend fun audioUnderstand(
        apiKey: String,
        model: GeminiModel,
        all: List<GeminiModel>,
        report: (LabStep) -> Unit
    ): LabOutcome {
        val tts = all.firstOrNull { it.supportsGenerateContent && it.id.contains("tts", ignoreCase = true) }
        var wav: ByteArray? = null
        var expectsWord = false
        if (tts != null) {
            report(LabStep("Making a spoken clip with ${tts.title}…"))
            val res = synthesize(apiKey, tts, "The secret word is banana.")
            val speech = res.speech
            if (speech != null) {
                wav = Wav.fromPcm16(speech.pcm, speech.rate)
                expectsWord = true
                report(LabStep("Spoken clip ready.", StepStatus.PASS))
            } else {
                report(LabStep("Could not make speech (${res.error}). Using a test tone instead."))
            }
        } else {
            report(LabStep("No speech (TTS) model in your list. Using a test tone instead."))
        }
        val clip = wav ?: Wav.fromPcm16(Wav.sine(2, 16000, 440.0), 16000)

        val prompt = if (expectsWord) "Transcribe this audio exactly. Reply with the transcript only."
        else "Describe this audio in one short sentence."
        report(LabStep("Sending the clip to ${model.title}…"))
        val body = JSONObject().put(
            "contents",
            JSONArray().put(
                JSONObject().put(
                    "parts",
                    JSONArray()
                        .put(JSONObject().put("text", prompt))
                        .put(
                            JSONObject().put(
                                "inlineData",
                                JSONObject()
                                    .put("mimeType", "audio/wav")
                                    .put("data", Base64.encodeToString(clip, Base64.NO_WRAP))
                            )
                        )
                )
            )
        )
val reply = postRetry(apiKey, "$BASE/${model.name}:generateContent", body)
        if (!reply.ok) {
            report(LabStep(errorText(reply), StepStatus.FAIL))
            return LabOutcome(false, "The model rejected audio input.")
        }
        val text = textOf(firstContent(reply.body)).trim()
        if (text.isBlank()) {
            report(LabStep("The model returned no text.", StepStatus.FAIL))
            return LabOutcome(false, "No answer to the audio clip.")
        }
        report(LabStep("Model said: ${text.take(200)}", StepStatus.PASS))
        return if (expectsWord) {
            if (text.contains("banana", ignoreCase = true)) {
                LabOutcome(true, "Audio understanding works: it heard the secret word.")
            } else {
                LabOutcome(false, "It accepted the audio but did not recognize the secret word.")
            }
        } else {
            LabOutcome(true, "The model accepts audio input (content could not be verified without a TTS model).")
        }
    }

    private suspend fun synthesize(apiKey: String, tts: GeminiModel, text: String): SpeechResult {
        val body = JSONObject()
            .put("contents", textContents(text))
            .put(
                "generationConfig",
                JSONObject()
                    .put("responseModalities", JSONArray().put("AUDIO"))
                    .put(
                        "speechConfig",
                        JSONObject().put(
                            "voiceConfig",
                            JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", "Kore"))
                        )
                    )
            )
        val reply = postRetry(apiKey, "$BASE/${tts.name}:generateContent", body)
        if (!reply.ok) return SpeechResult(null, errorText(reply))
        val parts = firstContent(reply.body)?.optJSONArray("parts")
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                val mime = inline.optString("mimeType")
                val data = inline.optString("data")
                if (data.isNotBlank() && mime.startsWith("audio/")) {
                    val rate = Regex("rate=(\\d+)").find(mime)?.groupValues?.get(1)?.toIntOrNull() ?: 24000
                    return SpeechResult(Speech(Base64.decode(data, Base64.DEFAULT), rate), null)
                }
            }
        }
        return SpeechResult(null, "The model returned no audio.")
    }

    // ------------------------------------------------------------------ VIDEO

    suspend fun videoUnderstand(
        apiKey: String,
        model: GeminiModel,
        mimeType: String,
        bytes: ByteArray,
        report: (LabStep) -> Unit
    ): LabOutcome = guarded {
        report(LabStep("Sending the clip to ${model.title}…"))
        val body = JSONObject().put(
            "contents",
            JSONArray().put(
                JSONObject().put(
                    "parts",
                    JSONArray()
                        .put(JSONObject().put("text", "Describe this video in one short sentence."))
                        .put(
                            JSONObject().put(
                                "inlineData",
                                JSONObject()
                                    .put("mimeType", mimeType)
                                    .put("data", Base64.encodeToString(bytes, Base64.NO_WRAP))
                            )
                        )
                )
            )
        )
        val reply = postRetry(apiKey, "$BASE/${model.name}:generateContent", body)
        if (!reply.ok) {
            report(LabStep(errorText(reply), StepStatus.FAIL))
            return@guarded LabOutcome(false, "The model rejected the video.")
        }
        val text = textOf(firstContent(reply.body)).trim()
        if (text.isBlank()) {
            report(LabStep("The model returned no text.", StepStatus.FAIL))
            return@guarded LabOutcome(false, "No answer to the video.")
        }
        report(LabStep("Model said: ${text.take(240)}", StepStatus.PASS))
        LabOutcome(true, "Video understanding works.")
    }

    suspend fun videoGenerate(apiKey: String, model: GeminiModel, report: (LabStep) -> Unit): LabOutcome = guarded {
        report(LabStep("Starting video generation. This can take several minutes and may cost money."))
        val start = postRetry(
            apiKey,
            "$BASE/${model.name}:predictLongRunning",
            JSONObject().put(
                "instances",
                JSONArray().put(JSONObject().put("prompt", "A simple red circle bouncing on a white background"))
            )
        )
        if (!start.ok) {
            report(LabStep(errorText(start), StepStatus.FAIL))
            return@guarded LabOutcome(false, "Google did not accept the video job.")
        }
        val opName = JSONObject(start.body).optString("name")
        if (opName.isBlank()) {
            report(LabStep("Google returned no job name.", StepStatus.FAIL))
            return@guarded LabOutcome(false, "No video job was created.")
        }
        report(LabStep("Job accepted. Waiting for it to finish…", StepStatus.PASS))

        val deadline = System.currentTimeMillis() + 6 * 60_000L
        var polls = 0
        while (System.currentTimeMillis() < deadline) {
            delay(10_000)
            polls++
            val r = get(apiKey, "$BASE/$opName")
            if (!r.ok) {
                report(LabStep(errorText(r), StepStatus.FAIL))
                return@guarded LabOutcome(false, "Checking the video job failed.")
            }
            val op = JSONObject(r.body)
            if (op.optBoolean("done")) {
                val error = op.optJSONObject("error")
                if (error != null) {
                    report(LabStep("Job failed: ${error.optString("message").take(200)}", StepStatus.FAIL))
                    return@guarded LabOutcome(false, "Video generation failed.")
                }
                val uri = op.optJSONObject("response")
                    ?.optJSONObject("generateVideoResponse")
                    ?.optJSONArray("generatedSamples")
                    ?.optJSONObject(0)
                    ?.optJSONObject("video")
                    ?.optString("uri")
                    .orEmpty()
                return@guarded if (uri.isNotBlank()) {
                    report(LabStep("A video was generated and is hosted by Google. It was not downloaded.", StepStatus.PASS))
                    LabOutcome(true, "Video generation works.")
                } else {
                    report(LabStep("The job finished but returned no video (it may have been filtered).", StepStatus.FAIL))
                    LabOutcome(false, "No video was returned.")
                }
            }
            if (polls % 3 == 0) report(LabStep("Still working… (${polls * 10} s)"))
        }
        LabOutcome(false, "Timed out after 6 minutes.")
    }
    // ------------------------------------------------------------------ helpers

    private suspend fun guarded(block: suspend () -> LabOutcome): LabOutcome = try {
        withContext(Dispatchers.IO) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        LabOutcome(false, "Network error. Check your internet connection.")
    } catch (e: Exception) {
        LabOutcome(false, "Unexpected or unreadable response from Google.")
    }

    private fun post(apiKey: String, url: String, payload: JSONObject): Reply {
        val request = Request.Builder()
            .url(url.toHttpUrl())
            .header("x-goog-api-key", apiKey)
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        http.newCall(request).execute().use { return Reply(it.code, it.body?.string().orEmpty()) }
    }

    private fun get(apiKey: String, url: String): Reply {
        val request = Request.Builder()
            .url(url.toHttpUrl())
            .header("x-goog-api-key", apiKey)
            .get()
            .build()
        http.newCall(request).execute().use { return Reply(it.code, it.body?.string().orEmpty()) }
    }

    /** Retries twice (3 s, then 6 s) on HTTP 429 so a brief rate limit does not fail a test. */
    private suspend fun postRetry(apiKey: String, url: String, payload: JSONObject): Reply {
        var attempt = 0
        while (true) {
            val reply = post(apiKey, url, payload)
            if (reply.code != 429 || attempt >= 2) return reply
            attempt++
            delay(3000L * attempt)
        }
    }

    private fun errorText(r: Reply): String {
        val message = runCatching {
            JSONObject(r.body).optJSONObject("error")?.optString("message").orEmpty()
        }.getOrDefault("").take(200)
        return "HTTP ${r.code}" + if (message.isNotBlank()) ": $message" else ""
    }

    private fun textContents(prompt: String): JSONArray = JSONArray().put(
        JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))
    )

    private fun firstContent(body: String): JSONObject? =
        JSONObject(body).optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")

    private fun textOf(content: JSONObject?): String {
        val parts = content?.optJSONArray("parts") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val t = parts.optJSONObject(i)?.optString("text").orEmpty()
            if (t.isNotEmpty()) sb.append(t)
        }
        return sb.toString()
    }

    private fun findFunctionCall(parts: JSONArray?): JSONObject? {
        if (parts == null) return null
        for (i in 0 until parts.length()) {
            val fc = parts.optJSONObject(i)?.optJSONObject("functionCall")
            if (fc != null) return fc
        }
        return null
    }

    private fun cosine(a: DoubleArray, b: DoubleArray): Double {
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        return dot / (sqrt(na) * sqrt(nb))
    }

    private fun f3(x: Double): String = String.format(Locale.US, "%.3f", x)

    private fun f1(x: Double): String = String.format(Locale.US, "%.1f", x)

    private companion object {
        const val BASE = "https://generativelanguage.googleapis.com/v1beta"
    }
}