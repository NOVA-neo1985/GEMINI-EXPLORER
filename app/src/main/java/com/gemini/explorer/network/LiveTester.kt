package com.gemini.explorer.network

import com.gemini.explorer.data.GeminiModel
import com.gemini.explorer.data.LabOutcome
import com.gemini.explorer.data.LabStep
import com.gemini.explorer.data.StepStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Tests the Gemini Live API (bidirectional WebSocket, BidiGenerateContent).
 * Google's documented way to connect is to pass the key as the `key` query parameter of the socket URL.
 * This class never logs it and never shows raw exception text, only sanitized summaries.
 */
class LiveTester(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .build()
) {

    private enum class Style(val label: String) {
        CLIENT_CONTENT("clientContent"),
        REALTIME_TEXT("realtimeInput.text")
    }

    private sealed class Ev {
        object Opened : Ev()
        class Msg(val json: JSONObject) : Ev()
        class Closed(val code: Int, val reason: String) : Ev()
        class Failed(val detail: String, val httpCode: Int?) : Ev()
    }

    private class Attempt {
        var ok = false
        var fatal = false
        var failure: String? = null
        val text = StringBuilder()
        val transcript = StringBuilder()
        var audioBytes = 0L
        var turnsCompleted = 0
        var interrupted = false
        var gotOutput = false
        var secondSent = false
        var sentWhileStreaming = false
    }

    suspend fun run(
        apiKey: String,
        model: GeminiModel,
        duplex: Boolean,
        report: (LabStep) -> Unit
    ): LabOutcome = withContext(Dispatchers.IO) {
        val combos = listOf(
            "TEXT" to Style.CLIENT_CONTENT,
            "AUDIO" to Style.CLIENT_CONTENT,
            "TEXT" to Style.REALTIME_TEXT,
            "AUDIO" to Style.REALTIME_TEXT
        )
        var lastFailure = "No attempt succeeded."
        for ((modality, style) in combos) {
            ensureActive()
            report(LabStep("Trying $modality replies via ${style.label}…"))
            val a = attempt(apiKey, model, modality, style, duplex, report)
            if (a.ok) return@withContext finish(a, duplex, modality, report)
            lastFailure = a.failure ?: lastFailure
            report(LabStep("Did not work: $lastFailure"))
            if (a.fatal) break
        }
        LabOutcome(false, "Could not complete a Live session. $lastFailure")
    }

    private fun finish(a: Attempt, duplex: Boolean, modality: String, report: (LabStep) -> Unit): LabOutcome {
        if (a.text.isNotEmpty()) report(LabStep("Text reply: ${a.text.toString().trim().take(160)}", StepStatus.PASS))
        if (a.audioBytes > 0) report(LabStep("Audio reply: about ${a.audioBytes / 1024} KB received.", StepStatus.PASS))
        if (a.transcript.isNotEmpty()) report(LabStep("Transcript: ${a.transcript.toString().trim().take(160)}", StepStatus.PASS))
        if (!duplex) return LabOutcome(true, "Live session works ($modality replies).")
        return if (a.sentWhileStreaming) {
            report(LabStep("Sent the second message while the first reply was still streaming.", StepStatus.PASS))
            if (a.interrupted) report(LabStep("The model reported the first reply was interrupted.", StepStatus.PASS))
            LabOutcome(true, "Duplex confirmed: input was accepted while output was streaming.")
        } else {
            LabOutcome(
                true,
                "The session works, but the first reply finished before the second message was sent, so overlap could not be proven."
            )
        }
    }

    // ------------------------------------------------------------------ one session

    private suspend fun attempt(
        apiKey: String,
        model: GeminiModel,
        modality: String,
        style: Style,
        duplex: Boolean,
        report: (LabStep) -> Unit
    ): Attempt {
        val a = Attempt()
        val events = Channel<Ev>(Channel.UNLIMITED)
        val ws = open(apiKey, events)
        try {
            val opened = next(events, 15_000)
            if (opened !is Ev.Opened) {
                fail(a, opened, "connect")
                return a
            }
            report(LabStep("Connected.", StepStatus.PASS))
            ws.send(setupMessage(model, modality).toString())

            var setupDone = false
            val setupEnd = System.currentTimeMillis() + 15_000
            while (!setupDone) {
                val ev = next(events, setupEnd - System.currentTimeMillis())
                when (ev) {
                    is Ev.Msg -> if (ev.json.has("setupComplete")) setupDone = true
                    null, is Ev.Closed, is Ev.Failed -> {
                        fail(a, ev, "setup")
                        return a
                    }
                    else -> Unit
                }
            }
            report(LabStep("Session setup accepted.", StepStatus.PASS))

            val first = if (duplex) "Count out loud from 1 to 40, one number per line, slowly."
            else "Say hello in one short sentence."
            sendUser(ws, style, first)
            report(LabStep("Sent: \"$first\""))

            val deadline = System.currentTimeMillis() + 40_000
            while (true) {
                val ev = next(events, deadline - System.currentTimeMillis())
                when (ev) {
                    null -> {
                        if (a.gotOutput && a.turnsCompleted >= 1 && (!duplex || a.secondSent)) {
                            a.ok = true
                        } else {
                            a.failure = "No complete reply within 40 seconds."
                        }
                        return a
                    }
                    is Ev.Msg -> {
                        consume(ev.json, a)
                        if (duplex && a.gotOutput && !a.secondSent) {
                            a.sentWhileStreaming = a.turnsCompleted == 0
                            a.secondSent = true
                            sendUser(ws, style, "Stop counting now and just say the word DONE.")
                            report(
                                LabStep(
                                    if (a.sentWhileStreaming) "Sent a second message while the reply was streaming."
                                    else "Sent a second message after the first reply had finished."
                                )
                            )
                        }
                        val finished = if (duplex) {
                            a.secondSent && (a.turnsCompleted >= 2 || (a.interrupted && a.turnsCompleted >= 1))
                        } else {
                            a.turnsCompleted >= 1
                        }
                        if (finished) {
                            a.ok = a.gotOutput
                            if (!a.ok) a.failure = "The turn finished with no output."
                            return a
                        }
                    }
                    is Ev.Closed, is Ev.Failed -> {
                        if (a.gotOutput && a.turnsCompleted >= 1 && (!duplex || a.secondSent)) {
                            a.ok = true
                        } else {
                            fail(a, ev, "the conversation")
                        }
                        return a
                    }
                    else -> Unit
                }
            }
        } finally {
            ws.cancel()
        }
        return a
    }

    private fun open(apiKey: String, events: Channel<Ev>): WebSocket {
        val url = WS_BASE.toHttpUrl().newBuilder().addQueryParameter("key", apiKey).build()
        val request = Request.Builder().url(url).build()
        return http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                events.trySend(Ev.Opened)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handle(text, events)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handle(bytes.utf8(), events)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                events.trySend(Ev.Closed(code, reason))
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                events.trySend(Ev.Closed(code, reason))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val body = response?.let { runCatching { it.peekBody(2048).string() }.getOrNull() }
                events.trySend(Ev.Failed(describeFailure(t, response?.code, body), response?.code))
            }
        })
    }
private fun handle(text: String, events: Channel<Ev>) {
        val json = try {
            JSONObject(text)
        } catch (e: Exception) {
            return
        }
        events.trySend(Ev.Msg(json))
    }

    private fun describeFailure(t: Throwable, code: Int?, body: String?): String {
        val google = body?.let {
            runCatching { JSONObject(it).optJSONObject("error")?.optString("message") }.getOrNull()
        }.orEmpty()
        return if (code != null) {
            "Handshake rejected (HTTP $code)" + if (google.isNotBlank()) ": ${google.take(200)}" else ""
        } else {
            "Connection error (${t.javaClass.simpleName})."
        }
    }

    private suspend fun next(events: Channel<Ev>, timeoutMs: Long): Ev? =
        if (timeoutMs <= 0) null else withTimeoutOrNull(timeoutMs) { events.receive() }

    private fun fail(a: Attempt, ev: Ev?, phase: String) {
        a.failure = when (ev) {
            null -> "Timed out during $phase."
            is Ev.Closed -> "The server closed the session during $phase (code ${ev.code}" +
                (if (ev.reason.isNotBlank()) ": ${ev.reason.take(200)}" else "") + ")."
            is Ev.Failed -> {
                if (ev.httpCode != null && phase == "connect") a.fatal = true
                ev.detail
            }
            else -> "Unexpected event during $phase."
        }
    }

    private fun setupMessage(model: GeminiModel, modality: String): JSONObject {
        val setup = JSONObject()
            .put("model", model.name)
            .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put(modality)))
        if (modality == "AUDIO") setup.put("outputAudioTranscription", JSONObject())
        return JSONObject().put("setup", setup)
    }

    private fun sendUser(ws: WebSocket, style: Style, text: String) {
        val msg = when (style) {
            Style.CLIENT_CONTENT -> JSONObject().put(
                "clientContent",
                JSONObject()
                    .put(
                        "turns",
                        JSONArray().put(
                            JSONObject().put("role", "user")
                                .put("parts", JSONArray().put(JSONObject().put("text", text)))
                        )
                    )
                    .put("turnComplete", true)
            )
            Style.REALTIME_TEXT -> JSONObject().put("realtimeInput", JSONObject().put("text", text))
        }
        ws.send(msg.toString())
    }

    private fun consume(json: JSONObject, a: Attempt) {
        val sc = json.optJSONObject("serverContent") ?: return
        if (sc.optBoolean("interrupted")) a.interrupted = true
        val parts = sc.optJSONObject("modelTurn")?.optJSONArray("parts")
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val p = parts.optJSONObject(i) ?: continue
                val t = p.optString("text")
                if (t.isNotEmpty()) {
                    a.text.append(t)
                    a.gotOutput = true
                }
                val data = p.optJSONObject("inlineData")?.optString("data").orEmpty()
                if (data.isNotEmpty()) {
                    a.audioBytes += data.length * 3L / 4L
                    a.gotOutput = true
                }
            }
        }
        val transcript = sc.optJSONObject("outputTranscription")?.optString("text").orEmpty()
        if (transcript.isNotEmpty()) {
            a.transcript.append(transcript)
            a.gotOutput = true
        }
        if (sc.optBoolean("turnComplete")) a.turnsCompleted++
    }

    private companion object {
        const val WS_BASE =
            "https://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    }
}