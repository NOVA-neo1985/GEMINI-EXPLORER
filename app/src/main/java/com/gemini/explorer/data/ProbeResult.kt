package com.gemini.explorer.data

enum class ProbeKind { TEXT, IMAGE, EMBEDDING }

enum class ProbeStatus { OK, FAILED, RATE_LIMITED, SKIPPED }

data class ProbeResult(
    val modelName: String,
    val modelId: String,
    val title: String,
    val kind: ProbeKind?,
    val status: ProbeStatus,
    val detail: String?,
    val sample: String?,
    val latencyMs: Long
)