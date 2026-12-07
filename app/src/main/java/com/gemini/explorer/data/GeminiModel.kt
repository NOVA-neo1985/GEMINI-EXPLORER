package com.gemini.explorer.data

/**
 * One entry from the official `models.list` response. Every field is taken directly from the API;
 * nullable fields are null when Google did not supply them.
 */
data class GeminiModel(
    val name: String,
    val baseModelId: String?,
    val version: String?,
    val displayName: String?,
    val description: String?,
    val inputTokenLimit: Long?,
    val outputTokenLimit: Long?,
    val supportedMethods: List<String>,
    val temperature: Double?,
    val maxTemperature: Double?,
    val topP: Double?,
    val topK: Int?,
    val thinking: Boolean?
) {
    /** Short ID without the "models/" resource prefix. */
    val id: String get() = name.removePrefix("models/")

    val title: String get() = displayName?.takeIf { it.isNotBlank() } ?: id

    /** Derived locally from the ID (text before the first dash); not an API field. */
    val family: String get() = deriveFamily(id)

    val supportsGeneration: Boolean get() = supportedMethods.any { it in GENERATION_METHODS }

    val supportsGenerateContent: Boolean get() = "generateContent" in supportedMethods

    companion object {
        val GENERATION_METHODS = setOf(
            "generateContent",
            "streamGenerateContent",
            "bidiGenerateContent",
            "generateText",
            "generateMessage"
        )

        fun deriveFamily(id: String): String {
            if (id.startsWith("text-embedding")) return "embedding"
            return id.substringBefore('-').ifBlank { id }
        }
    }
}

data class ModelPage(
    val models: List<GeminiModel>,
    val nextPageToken: String?
)