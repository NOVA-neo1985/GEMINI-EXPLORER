package com.gemini.explorer.network

import com.gemini.explorer.data.GeminiModel
import com.gemini.explorer.data.ProbeKind
import com.gemini.explorer.data.ProbeResult
import com.gemini.explorer.data.ProbeStatus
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
import java.util.concurrent.TimeUnit

/**
 * Sends one tiny, real request to a model through the official Gemini API and reports whether it answered.
 *  - models listing "generateContent": text prompt (image-named models get an image request first)
 *  - Imagen models listing "predict":   models.predict with an image prompt
 *  - models listing "embedContent":     models.embedContent
 * Models with no safe, documented one-shot test (e.g. long-running video jobs) are reported as SKIPPED.
 * The key is sent only in the x-goog-api-key header and is never logged.
 */
class ModelScout(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .build()
) {

    private class Reply(val code: Int, val body: String)

    private class Outcome(
        val kind: ProbeKind?,
        val status: ProbeStatus,
        val detail: String?,
        val sample: String?
    )

    suspend fun probe(apiKey: String, model: GeminiModel): ProbeResult {
        val started = System.currentTimeMillis()
        val outcome = try {
            withContext(Dispatchers.IO) { dispatch(apiKey, model) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            fail("Network error. Check your connection.")
        } catch (e: Exception) {
            fail("Unreadable or unexpected response.")
        }
        return ProbeResult(
            modelName = model.name,
            modelId = model.id,
            title = model.title,
            kind = outcome.kind,
            status = outcome.status,
            detail = outcome.detail,
            sample = outcome.sample,
            latencyMs = System.currentTimeMillis() - started
        )
    }

    // ------------------------------------------------------------------ probes

    private suspend fun dispatch(apiKey: String, model: GeminiModel): Outcome {
        val methods = model.supportedMethods
        return when {
            "generateContent" in methods -> probeGenerate(apiKey, model)
            "predict" in methods && model.id.contains("imagen", ignoreCase = true) -> probeImagen(apiKey, model)
            "embedContent" in methods -> probeEmbed(apiKey, model)
            "predictLongRunning" in methods ->
                skipped("Runs as a long background job, so Scout does not test it.")
            else -> skipped(
                "No safe one-shot test for methods: " + methods.joinToString().ifBlank { "none listed" }
            )
        }
    }

    private suspend fun probeGenerate(apiKey: String, model: GeminiModel): Outcome {
        val url = "$BASE/${model.name}:generateContent"
        val textBody = JSONObject().put("contents", contents("Reply with the single word: OK"))
        val imageBody = JSONObject()
            .put("contents", contents("Generate a simple small red circle on a white background."))
            .put(
                "generationConfig",
                JSONObject().put("responseModalities", JSONArray().put("TEXT").put("IMAGE"))
            )
        val bodies = if (model.id.contains("image", ignoreCase = true)) listOf(imageBody, textBody)
        else listOf(textBody)

        var last: Outcome = fail("No attempt was made.")
        for (body in bodies) {
            val reply = postWithRetry(apiKey, url, body)
            if (reply.code in 200..299) {
                val parsed = parseGenerate(reply.body)
                if (parsed != null) return parsed
                last = fail("The model returned no candidates.")
            } else {
                last = failure(reply)
            }
        }
        return last
    }

    private suspend fun probeImagen(apiKey: String, model: GeminiModel): Outcome {
        val payload = JSONObject()
            .put(
                "instances",
                JSONArray().put(JSONObject().put("prompt", "A small red circle on a white background"))
            )
            .put("parameters", JSONObject().put("sampleCount", 1))
        val reply = postWithRetry(apiKey, "$BASE/${model.name}:predict", payload)
        if (reply.code !in 200..299) return failure(reply)
        val predictions = JSONObject(reply.body).optJSONArray("predictions")
        return if (predictions != null && predictions.length() > 0) {
            ok(ProbeKind.IMAGE, "Generated an image.")
        } else {
            fail("The model returned no images.")
        }
    }

    private suspend fun probeEmbed(apiKey: String, model: GeminiModel): Outcome {
        val payload = JSONObject().put(
            "content",
            JSONObject().put("parts", JSONArray().put(JSONObject().put("text", "hello")))
        )
        val reply = postWithRetry(apiKey, "$BASE/${model.name}:embedContent", payload)
        if (reply.code !in 200..299) return failure(reply)
        val values = JSONObject(reply.body).optJSONObject("embedding")?.optJSONArray("values")
        return if (values != null && values.length() > 0) {
            ok(ProbeKind.EMBEDDING, "Returned a vector with ${values.length()} dimensions.")
        } else {
            fail("The model returned no embedding.")
        }
    }

    // ------------------------------------------------------------------ parsing

    private fun parseGenerate(body: String): Outcome? {
        val root = JSONObject(body)
        val candidates = root.optJSONArray("candidates")
        if (candidates == null || candidates.length() == 0) return null
        val candidate = candidates.getJSONObject(0)
        val parts = candidate.optJSONObject("content")?.optJSONArray("parts")

        val text = StringBuilder()
        var imageMime: String? = null
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                if (part.has("text")) text.append(part.optString("text"))
                val inline = part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data")
                val mime = inline?.optString("mimeType").orEmpty().ifBlank { inline?.optString("mime_type").orEmpty() }
                if (mime.startsWith("image/")) imageMime = mime
            }
        }
        val finish = candidate.optString("finishReason")
        return if (imageMime != null) {
            ok(ProbeKind.IMAGE, "Generated an image ($imageMime).")
        } else {
            val sample = text.toString().trim().take(200)
            ok(
                ProbeKind.TEXT,
                sample.ifBlank { "(empty reply" + if (finish.isNotBlank()) ", finish reason: $finish)" else ")" }
            )
        }
    }

    // ------------------------------------------------------------------ http

    private fun post(apiKey: String, url: String, payload: JSONObject): Reply {
        val request = Request.Builder()
            .url(url.toHttpUrl())
            .header("x-goog-api-key", apiKey)
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        http.newCall(request).execute().use { return Reply(it.code, it.body?.string().orEmpty()) }
    }

    /** Retries twice (3 s, then 6 s) when Google answers 429 so a brief rate limit does not hide a model. */
    private suspend fun postWithRetry(apiKey: String, url: String, payload: JSONObject): Reply {
        var attempt = 0
        while (true) {
            val reply = post(apiKey, url, payload)
            if (reply.code != 429 || attempt >= 2) return reply
            attempt++
            delay(3000L * attempt)
        }
    }

    private fun contents(prompt: String): JSONArray = JSONArray().put(
        JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))
    )

    // ------------------------------------------------------------------ outcomes

    private fun ok(kind: ProbeKind, sample: String?) = Outcome(kind, ProbeStatus.OK, null, sample)

    private fun fail(detail: String) = Outcome(null, ProbeStatus.FAILED, detail, null)

    private fun skipped(detail: String) = Outcome(null, ProbeStatus.SKIPPED, detail, null)

    private fun failure(reply: Reply): Outcome {
        val message = runCatching {
            JSONObject(reply.body).optJSONObject("error")?.optString("message").orEmpty()
        }.getOrDefault("").take(160)
        val detail = "HTTP ${reply.code}" + if (message.isNotBlank()) ": $message" else ""
        val status = if (reply.code == 429) ProbeStatus.RATE_LIMITED else ProbeStatus.FAILED
        return Outcome(null, status, detail, null)
    }

    private companion object {
        const val BASE = "https://generativelanguage.googleapis.com/v1beta"
    }
}