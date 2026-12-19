package com.gemini.explorer.data

enum class LabTest(val label: String, val needs: String, val blurb: String) {
    LIVE(
        "LIVE", "bidiGenerateContent",
        "Opens a real-time Live session (WebSocket), sends one message and checks the model answers in text or audio."
    ),
    DUPLEX(
        "DUPLEX", "bidiGenerateContent",
        "Opens a Live session and sends a second message while the first reply is still streaming, to check input and output work at the same time."
    ),
    EMBEDDING(
        "EMBEDDING", "embedContent",
        "Embeds three sentences and checks the vectors make sense: two similar sentences should score closer than an unrelated one."
    ),
    TOOLS(
        "TOOLS", "generateContent",
        "Gives the model a fake get_weather function, checks it calls it with the right city, then sends a result back and checks the final answer."
    ),
    AUDIO(
        "AUDIO", "generateContent",
        "Speech (TTS) models say a sentence out loud, so turn your volume up. Other models receive a spoken clip and are asked to transcribe it."
    ),
    VIDEO(
        "VIDEO", "generateContent, or a Veo model",
        "Video-reading models get a clip you pick (max 8 MB). Veo video-generation models create a short clip, which takes minutes and costs money on paid keys."
    );

    fun supports(m: GeminiModel): Boolean = when (this) {
        LIVE, DUPLEX -> "bidiGenerateContent" in m.supportedMethods
        EMBEDDING -> "embedContent" in m.supportedMethods
        TOOLS, AUDIO -> m.supportsGenerateContent
        VIDEO -> m.supportsGenerateContent ||
            ("predictLongRunning" in m.supportedMethods && m.id.contains("veo", ignoreCase = true))
    }
}

enum class StepStatus { INFO, PASS, FAIL }

data class LabStep(val text: String, val status: StepStatus = StepStatus.INFO)

data class LabOutcome(val passed: Boolean, val summary: String)

data class LabState(
    val running: Boolean = false,
    val test: LabTest? = null,
    val modelTitle: String? = null,
    val steps: List<LabStep> = emptyList(),
    val outcome: LabOutcome? = null,
    val canReplay: Boolean = false
)

/** Thrown for problems with the user's own input (e.g. a video that is too large). Message is safe to show. */
class LabInputException(message: String) : Exception(message)