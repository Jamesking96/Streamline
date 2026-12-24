package com.james.ytbrowser

import android.net.Uri

/**
 * Decides which top-level pages the app may load. Everything else is refused
 * (and handed to the phone's normal browser).
 *
 * Only navigations go through here. Page subresources such as video streams
 * (googlevideo.com) and thumbnails (ytimg.com) load normally.
 */
object DomainPolicy {

    private val allowedHosts = listOf(
        "youtube.com",           // www., m., music., accounts. etc.
        "youtu.be",
        "youtube-nocookie.com",
        "accounts.google.com",   // sign-in
        "consent.google.com",    // cookie consent (EU/UK)
    )

    private val internalSchemes = setOf("about", "data", "blob", "moz-extension", "resource")

    fun isAllowed(url: String): Boolean {
        val uri = Uri.parse(url)
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme in internalSchemes) return true
        if (scheme != "https" && scheme != "http") return false

        val host = uri.host?.lowercase() ?: return false
        return allowedHosts.any { host == it || host.endsWith(".$it") }
    }
}
