package net.calibredroid.data

import kotlinx.serialization.json.Json

/** JSON settings tolerant of calibre's output: extra fields, and nulls where we have defaults. */
val CalibreJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    explicitNulls = false
}
