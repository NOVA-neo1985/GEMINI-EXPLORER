package com.gemini.explorer.network

enum class ApiErrorKind { INVALID_KEY, PERMISSION, NOT_FOUND, RATE_LIMIT, SERVER, NETWORK, PARSE, OTHER }

/** All API failures are surfaced as this type; [message] is always safe to show to the user. */
class ApiException(
    val kind: ApiErrorKind,
    userMessage: String,
    cause: Throwable? = null
) : Exception(userMessage, cause)