package com.cairnlabs.core.backup.drive

/**
 * The parts of the Android transport that need no network, kept here so the
 * JVM tests reach them ([com.cairnlabs.core.backup.drive.net.UrlConnectionTransport]
 * itself is Android only and the only code that opens a connection, rule 3).
 */
internal object HttpWire {

    /**
     * The request line's method and the headers it needs. The transport sends
     * a PATCH as a POST with `X-HTTP-Method-Override: PATCH`, which Google's
     * own clients use for transports without PATCH. To be confirmed on the phone.
     */
    fun wireMethod(method: String): Pair<String, Map<String, String>> =
        if (method == "PATCH") "POST" to mapOf("X-HTTP-Method-Override" to "PATCH") else method to emptyMap()

    /**
     * [url] with [query] after a `?`, each name and value passed through [encode]
     * (percent-encoding of the UTF-8 bytes). No `?` is added for an empty list.
     */
    fun withQuery(url: String, query: List<Pair<String, String>>, encode: (String) -> String): String {
        if (query.isEmpty()) return url
        return url + "?" + query.joinToString("&") { (name, value) -> encode(name) + "=" + encode(value) }
    }

    /**
     * Response header fields as one map with lower case names. A name seen
     * twice (in any case) has its values joined with ", ". The status line,
     * which the platform reports under a null name, is dropped.
     */
    fun lowerCaseHeaders(fields: Map<String?, List<String?>?>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for ((name, values) in fields) {
            if (name == null || values == null) continue
            val joined = values.filterNotNull().joinToString(", ")
            val key = name.lowercase()
            out[key] = out[key]?.let { "$it, $joined" } ?: joined
        }
        return out
    }
}
