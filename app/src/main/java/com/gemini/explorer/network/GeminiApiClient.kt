package com.gemini.explorer.network

import com.gemini.explorer.data.GeminiModel
import com.gemini.explorer.data.ModelPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Thin client for the official Gemini API (https://generativelanguage.googleapis.com/v1beta).
 * Endpoints used:
 *   GET  /v1beta/models                     (models.list, with pageSize / pageToken)
 *   POST /v1beta/{model}:generateContent    (models.generateContent)
 * The key is sent only in the `x-goog-api-key` header (never in the URL) and is never logged.
 */
class GeminiApiClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .build()
) {

    /** Validates the key with one real, minimal models.list request. Throws [ApiException] on failure. */
    suspend fun validateKey(apiKey: String) {
        listModelsPage(apiKey, pageToken = null, pageSize = 1)
    }

    /** Follows nextPageToken until the API reports no more pages. */
    suspend fun listAllModels(apiKey: String): List<GeminiModel> {
        val all = ArrayList<GeminiModel>()
        var token: String? = null
        var pages = 0
        do {
            val page = listModelsPage(apiKey, token, PAGE_SIZE)
            all.addAll(page.models)
            token = page.nextPageToken
            pages++
        } while (!token.isNullOrEmpty() && pages < MAX_PAGES)
        return all
    }

    suspend fun listModelsPage(apiKey: String, pageToken: String?, pageSize: Int): ModelPage =
        withContext(Dispatchers.IO) {
            val url = "$BASE/models".toHttpUrl().newBuilder()
                .addQueryParameter("pageSize", pageSize.toString())
                .apply { if (!pageToken.isNullOrEmpty()) addQueryParameter("pageToken", pageToken) }
                .build()
            val request = Request.Builder()
                .url(url)
                .header("x-goog-api-key", apiKey)
                .get()
                .build()
            val body = execute(request)
            try {
                val root = JSONObject(body)
                val arr = root.optJSONArray("models") ?: JSONArray()
                val models = (0 until arr.length()).mapNotNull { i ->
                    arr.optJSONObject(i)?.let(::parseModel)
                }
                ModelPage(models, root.str("nextPageToken"))
            } catch (e: JSONException) {
                throw ApiException(ApiErrorKind.PARSE, "Google returned a response this app could not read.", e)
            }
        }

    /** Sends a single text prompt via models.generateContent and returns the response text. */
    suspend fun generateText(apiKey: String, modelName: String, prompt: String): String =
        withContext(Dispatchers.IO) {
            val url = "$BASE/$modelName:generateContent".toHttpUrl()
            val payload = JSONObject().put(
                "contents",
                JSONArray().put(
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                )
            )
            val request = Request.Builder()
                .url(url)
                .header("x-goog-api-key", apiKey)
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            val body = execute(request)
            try {
                val root = JSONObject(body)
                val candidates = root.optJSONArray("candidates")
                if (candidates == null || candidates.length() == 0) {
                    val reason = root.optJSONObject("promptFeedback")?.str("blockReason")
                    throw ApiException(
                        ApiErrorKind.OTHER,
                        if (reason != null) "The prompt was blocked by Google (reason: $reason)."
                        else "The model returned no candidates."
                    )
                }
                val candidate = candidates.getJSONObject(0)
                val parts = candidate.optJSONObject("content")?.optJSONArray("parts")
                val text = buildString {
                    if (parts != null) {
                        for (i in 0 until parts.length()) {
                            parts.optJSONObject(i)?.str("text")?.let { append(it) }
                        }
                    }
                }
                if (text.isBlank()) {
                    val finish = candidate.str("finishReason")
                    throw ApiException(
                        ApiErrorKind.OTHER,
                        "The model returned no text" + if (finish != null) " (finish reason: $finish)." else "."
                    )
                }
                text
            } catch (e: JSONException) {
                throw ApiException(ApiErrorKind.PARSE, "Google returned a response this app could not read.", e)
            }
        }

    // ---------------------------------------------------------------- internals

    private fun execute(request: Request): String {
        val (code, body) = try {
            http.newCall(request).execute().use { it.code to (it.body?.string().orEmpty()) }
        } catch (e: IOException) {
            throw ApiException(
                ApiErrorKind.NETWORK,
                "Network failure. Check your internet connection and try again.",
                e
            )
        }
        if (code !in 200..299) throw toApiException(code, body)
        return body
    }

    private fun toApiException(code: Int, body: String): ApiException {
        val googleMessage = runCatching {
            JSONObject(body).optJSONObject("error")?.str("message")
        }.getOrNull()
        val suffix = if (googleMessage != null) " Google says: $googleMessage" else ""
        val keyRejected = code == 401 ||
            body.contains("API_KEY_INVALID") ||
            (code == 400 && googleMessage?.contains("API key", ignoreCase = true) == true)

        return when {
            keyRejected -> ApiException(
                ApiErrorKind.INVALID_KEY,
                "The API key was rejected. Check that it is correct and enabled for the Gemini API.$suffix"
            )
            code == 403 -> ApiException(
                ApiErrorKind.PERMISSION,
                "Permission denied (HTTP 403). The key may not be allowed to use this API or model, " +
                    "or your account/region may be restricted.$suffix"
            )
            code == 404 -> ApiException(
                ApiErrorKind.NOT_FOUND,
                "Not found (HTTP 404). The model is unavailable or does not support this method.$suffix"
            )
            code == 429 -> ApiException(
                ApiErrorKind.RATE_LIMIT,
                "Rate limit or quota reached (HTTP 429). Wait a bit and try again.$suffix"
            )
            code in 500..599 -> ApiException(
                ApiErrorKind.SERVER,
                "Google's service returned an error (HTTP $code). Try again later.$suffix"
            )
            else -> ApiException(ApiErrorKind.OTHER, "Google API error (HTTP $code).$suffix")
        }
    }

    private fun parseModel(o: JSONObject): GeminiModel {
        val methodsArr = o.optJSONArray("supportedGenerationMethods")
        val methods = if (methodsArr == null) emptyList()
        else (0 until methodsArr.length()).mapNotNull { methodsArr.optString(it).takeIf { s -> s.isNotBlank() } }
        return GeminiModel(
            name = o.optString("name"),
            baseModelId = o.str("baseModelId"),
            version = o.str("version"),
            displayName = o.str("displayName"),
            description = o.str("description"),
            inputTokenLimit = o.lng("inputTokenLimit"),
            outputTokenLimit = o.lng("outputTokenLimit"),
            supportedMethods = methods,
            temperature = o.dbl("temperature"),
            maxTemperature = o.dbl("maxTemperature"),
            topP = o.dbl("topP"),
            topK = o.lng("topK")?.toInt(),
            thinking = if (o.has("thinking") && !o.isNull("thinking")) o.optBoolean("thinking") else null
        )
    }

    private fun JSONObject.str(key: String): String? =
        if (has(key) && !isNull(key)) optString(key).takeIf { it.isNotBlank() } else null

    private fun JSONObject.lng(key: String): Long? =
        if (has(key) && !isNull(key)) optLong(key) else null

    private fun JSONObject.dbl(key: String): Double? =
        if (has(key) && !isNull(key)) optDouble(key) else null

    private companion object {
        const val BASE = "https://generativelanguage.googleapis.com/v1beta"
        const val PAGE_SIZE = 1000
        const val MAX_PAGES = 50
    }
}