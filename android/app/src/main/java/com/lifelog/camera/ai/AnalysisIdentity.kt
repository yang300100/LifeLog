package com.lifelog.camera.ai

/** A response is accepted only when it describes exactly one requested clip, and is valid. */
internal fun <T> singleValidResult(results: List<T>, isValid: (T) -> Boolean): T? =
    results.singleOrNull()?.takeIf(isValid)
