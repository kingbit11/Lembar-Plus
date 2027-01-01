// Adapted from https://github.com/recloudstream/cloudstream
// Copyright CloudStream contributors, GPL-3.0
package com.lagradost.cloudstream3.network

import com.lagradost.cloudstream3.USER_AGENT
import okhttp3.Headers
import okhttp3.Headers.Companion.toHeaders

fun getHeaders(headers: Map<String, String>, cookie: Map<String, String>): Headers {
    val cookies = if (cookie.isEmpty()) {
        emptyMap()
    } else {
        mapOf("Cookie" to cookie.entries.joinToString(" ") { "${it.key}=${it.value};" })
    }
    return (mapOf("user-agent" to USER_AGENT) + headers + cookies).toHeaders()
}
