package org.baconana.mybeautifulgit_chan.forge

import java.io.IOException
import java.net.http.HttpTimeoutException
import kotlinx.coroutines.CancellationException
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeAuthScheme
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeConnection
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeConnectionState
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeError
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeErrorKind
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeOutcome
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeProvider
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeProviders
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeRateLimit
import org.baconana.mybeautifulgit_chan.domain.forge.forgeErrorFromStatus

/** Raw provider response plus safe headers; adapters parse [body] themselves. */
data class ForgeApiPayload(
    val status: Int,
    val body: String,
    val headers: Map<String, List<String>> = emptyMap(),
    val truncated: Boolean = false,
) {
    fun header(name: String): String? = headers.entries
        .firstOrNull { it.key.equals(name, ignoreCase = true) }
        ?.value
        ?.firstOrNull()
}

/**
 * Provider HTTP facade shared by all adapters.
 *
 * Responsibilities:
 * - resolve a path against the descriptor's fixed HTTPS base;
 * - add the provider's auth header without ever putting a token in the URL;
 * - refuse requests for disabled/expired connections and exhausted rate limits;
 * - cache successful GETs and return stale data when the network or provider fails;
 * - never retry automatically and never follow redirects.
 *
 * The token is passed per call, so this class holds no account secret and one
 * instance can serve every connection.
 */
class ForgeApiClient(
    private val transport: ForgeTransport,
    private val cache: ForgeCache<ForgeCacheKey, ForgeApiPayload> =
        ForgeCache(DEFAULT_CACHE_TTL_MS),
    private val rateLimiter: ForgeRateLimiter = ForgeRateLimiter(),
    private val now: () -> Long = System::currentTimeMillis,
    private val networkAvailable: () -> Boolean = { true },
) : AutoCloseable {

    suspend fun get(
        connection: ForgeConnection,
        token: String,
        path: String,
        useCache: Boolean = true,
        refresh: Boolean = false,
    ): ForgeOutcome<ForgeApiPayload> = request(
        connection = connection,
        token = token,
        method = "GET",
        path = path,
        body = null,
        useCache = useCache,
        refresh = refresh,
    )

    suspend fun postJson(
        connection: ForgeConnection,
        token: String,
        path: String,
        json: String,
    ): ForgeOutcome<ForgeApiPayload> = sendJson(connection, token, "POST", path, json)

    suspend fun putJson(
        connection: ForgeConnection,
        token: String,
        path: String,
        json: String,
    ): ForgeOutcome<ForgeApiPayload> = sendJson(connection, token, "PUT", path, json)

    suspend fun patchJson(
        connection: ForgeConnection,
        token: String,
        path: String,
        json: String,
    ): ForgeOutcome<ForgeApiPayload> = sendJson(connection, token, "PATCH", path, json)

    private suspend fun sendJson(
        connection: ForgeConnection,
        token: String,
        method: String,
        path: String,
        json: String,
    ): ForgeOutcome<ForgeApiPayload> = request(
        connection = connection,
        token = token,
        method = method,
        path = path,
        body = json,
        useCache = false,
        refresh = true,
    )

    /**
     * Drops a cached GET after a successful mutation makes it obsolete. The
     * path is resolved exactly like [get], so it cannot evict another origin.
     */
    fun invalidate(connection: ForgeConnection, path: String) {
        val provider = ForgeProviders.byId(connection.providerId) ?: return
        if (!provider.supports(connection.host)) return
        val url = ForgeEndpoints.resolve(provider, path) ?: return
        cache.invalidate(ForgeCacheKey(connection.id, "GET", url))
    }

    private suspend fun request(
        connection: ForgeConnection,
        token: String,
        method: String,
        path: String,
        body: String?,
        useCache: Boolean,
        refresh: Boolean,
    ): ForgeOutcome<ForgeApiPayload> {
        val provider = ForgeProviders.byId(connection.providerId)
            ?: return failure(
                ForgeError(ForgeErrorKind.InvalidRequest, "Unknown provider"),
                key = null,
            )
        if (!provider.supports(connection.host)) {
            return failure(
                ForgeError(ForgeErrorKind.InvalidRequest, "Provider does not serve this host"),
                key = null,
            )
        }
        if (token.isBlank()) {
            return failure(
                ForgeError(ForgeErrorKind.Unauthorized, "Sign-in required", statusCode = 401),
                key = null,
            )
        }
        if (!connection.enabled) {
            return failure(
                ForgeError(ForgeErrorKind.Forbidden, "Connection is disabled"),
                key = null,
            )
        }
        when (connection.state) {
            ForgeConnectionState.Expired -> return failure(
                ForgeError(ForgeErrorKind.Unauthorized, "Connection expired", statusCode = 401),
                key = null,
            )

            ForgeConnectionState.Error -> return failure(
                ForgeError(ForgeErrorKind.Forbidden, "Connection needs attention"),
                key = null,
            )

            else -> Unit
        }

        val url = ForgeEndpoints.resolve(provider, path)
            ?: return failure(
                ForgeError(ForgeErrorKind.InvalidRequest, "Invalid provider endpoint"),
                key = null,
            )
        val key = ForgeCacheKey(connection.id, method.uppercase(), url)
        val cacheable = method.equals("GET", ignoreCase = true) && useCache
        val cached = if (cacheable) cache.get(key, allowStale = true) else null

        if (cacheable && !refresh) {
            cache.get(key)?.let { hit ->
                return ForgeOutcome.Success(
                    value = hit.value,
                    fromCache = true,
                    stale = false,
                    fetchedAtEpochMillis = hit.fetchedAtEpochMillis,
                )
            }
        }

        if (!networkAvailable()) {
            return failure(
                ForgeError(ForgeErrorKind.Offline, "Network is unavailable"),
                key = if (cacheable) key else null,
            )
        }

        val blocked = rateLimiter.blocked(connection.id)
        if (blocked != null) {
            val requestTime = now()
            val until = blocked.blockedUntil(requestTime)
                ?: requestTime + ForgeRateLimit.DEFAULT_BLOCK_MS
            val error = ForgeError(
                kind = ForgeErrorKind.RateLimited,
                message = "Rate limit exceeded",
                statusCode = 429,
                rateLimit = blocked,
                retryAfterSeconds = ((until - requestTime + 999) / 1_000).coerceAtLeast(1),
            )
            return failure(error, key = if (cacheable) key else null)
        }

        val request = ForgeHttpRequest(
            method = method.uppercase(),
            url = url,
            headers = headers(provider, token, body != null) +
                conditionalHeaders(cached?.value),
            body = body,
        )
        return try {
            val response = transport.send(request)
            val receivedAt = now()
            val rateLimit = ForgeRateLimits.parse(response.headers, receivedAt)?.also {
                rateLimiter.record(connection.id, it)
            }
            if (cacheable && response.status == 304) {
                val entry = cache.get(key, allowStale = true)
                if (entry != null) {
                    val refreshed = cache.put(key, entry.value)
                    return ForgeOutcome.Success(
                        value = entry.value,
                        fromCache = true,
                        stale = false,
                        fetchedAtEpochMillis = refreshed.fetchedAtEpochMillis,
                        rateLimit = rateLimit,
                    )
                }
            }
            if (response.status in 200..299) {
                val payload = ForgeApiPayload(
                    status = response.status,
                    body = response.body,
                    headers = response.headers,
                    truncated = response.truncated,
                )
                val hit = if (cacheable) cache.put(key, payload) else null
                ForgeOutcome.Success(
                    value = payload,
                    fromCache = false,
                    stale = false,
                    fetchedAtEpochMillis = hit?.fetchedAtEpochMillis ?: receivedAt,
                    rateLimit = rateLimit,
                )
            } else {
                val error = forgeErrorFromStatus(
                    status = response.status,
                    body = response.body,
                    rateLimit = rateLimit ?: rateLimiter.current(connection.id),
                    nowEpochMillis = receivedAt,
                )
                val stale = if (cacheable && error.kind in STALE_KINDS) {
                    cache.get(key, allowStale = true)?.value
                } else {
                    null
                }
                ForgeOutcome.Failure(error, staleValue = stale)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: HttpTimeoutException) {
            failure(
                ForgeError(ForgeErrorKind.Timeout, "Provider request timed out"),
                key = if (cacheable) key else null,
            )
        } catch (_: IOException) {
            failure(
                ForgeError(ForgeErrorKind.Offline, "Network request failed"),
                key = if (cacheable) key else null,
            )
        } catch (_: Exception) {
            failure(
                ForgeError(ForgeErrorKind.Network, "Provider request failed"),
                key = if (cacheable) key else null,
            )
        }
    }

    /** Validators are sent only to the fixed provider origin from the cache key. */
    private fun conditionalHeaders(cached: ForgeApiPayload?): Map<String, String> {
        if (cached == null) return emptyMap()
        return buildMap {
            cached.header("ETag")
                ?.takeIf { it.isNotBlank() }
                ?.let { put("If-None-Match", it) }
            cached.header("Last-Modified")
                ?.takeIf { it.isNotBlank() }
                ?.let { put("If-Modified-Since", it) }
        }
    }

    private fun headers(
        provider: ForgeProvider,
        token: String,
        hasBody: Boolean,
    ): Map<String, String> = buildMap {
        put("User-Agent", USER_AGENT)
        provider.requestHeaders.forEach { (name, value) -> put(name, value) }
        if (hasBody) put("Content-Type", "application/json; charset=utf-8")
        when (provider.authScheme) {
            ForgeAuthScheme.Bearer -> put("Authorization", "Bearer $token")
            ForgeAuthScheme.PrivateToken -> put("PRIVATE-TOKEN", token)
        }
    }

    private fun failure(
        error: ForgeError,
        key: ForgeCacheKey?,
    ): ForgeOutcome.Failure<ForgeApiPayload> = ForgeOutcome.Failure(
        error = error,
        staleValue = key?.let { cache.get(it, allowStale = true)?.value },
    )

    override fun close() {
        (transport as? AutoCloseable)?.close()
    }

    companion object {
        const val USER_AGENT = "MyBeautifulGit-chan/1.1"
        const val DEFAULT_CACHE_TTL_MS: Long = 60_000

        private val STALE_KINDS = setOf(
            ForgeErrorKind.RateLimited,
            ForgeErrorKind.NotModified,
            ForgeErrorKind.Server,
            ForgeErrorKind.Network,
            ForgeErrorKind.Offline,
            ForgeErrorKind.Timeout,
        )
    }
}
