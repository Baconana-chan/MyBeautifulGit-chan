package org.baconana.mybeautifulgit_chan.forge

import org.baconana.mybeautifulgit_chan.domain.forge.ForgeProvider
import java.net.URI

/**
 * Builds provider URLs only from the descriptor's fixed HTTPS base.
 *
 * A path may contain a query, but never an authority, user info, whitespace or
 * a different host. This is the last line of defence against sending a token to
 * an attacker-controlled host through a crafted repository name.
 */
object ForgeEndpoints {
    const val MAX_PATH_LENGTH = 2_048
    const val MAX_URL_LENGTH = 4_096

    fun resolve(provider: ForgeProvider, path: String): String? {
        val base = provider.apiBaseUrl?.trim().orEmpty()
        if (base.isEmpty()) return null
        val baseUri = runCatching { URI(base) }.getOrNull() ?: return null
        if (!baseUri.scheme.equals("https", ignoreCase = true)) return null
        if (baseUri.rawUserInfo != null || baseUri.host.isNullOrBlank()) return null
        if (baseUri.port != -1 && baseUri.port != 443) return null

        val cleanPath = path
        if (cleanPath.isEmpty() || cleanPath.length > MAX_PATH_LENGTH) return null
        if (!cleanPath.startsWith("/") || cleanPath.startsWith("//")) return null
        if (cleanPath.any { it.isWhitespace() || it.isISOControl() }) return null
        if (cleanPath.contains('\\')) return null

        val url = base.trimEnd('/') + cleanPath
        if (url.length > MAX_URL_LENGTH) return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (!uri.host.equals(baseUri.host, ignoreCase = true)) return null
        if (uri.rawUserInfo != null) return null
        if (uri.port != -1 && uri.port != 443) return null
        return uri.toASCIIString()
    }

    /** True when [url] stays on the provider's fixed HTTPS origin. */
    fun isAllowed(provider: ForgeProvider, url: String): Boolean {
        val base = provider.apiBaseUrl?.trim().orEmpty()
        if (base.isEmpty()) return false
        val baseUri = runCatching { URI(base) }.getOrNull() ?: return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        return uri.scheme.equals("https", ignoreCase = true) &&
            baseUri.host.equals(uri.host, ignoreCase = true) &&
            (uri.port == -1 || uri.port == 443) &&
            uri.rawUserInfo == null
    }
}
