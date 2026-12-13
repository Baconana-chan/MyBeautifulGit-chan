package org.baconana.mybeautifulgit_chan.forge

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * A request as seen by the transport. [toString] deliberately omits headers and
 * body so an accidental log line cannot leak an Authorization token.
 */
data class ForgeHttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
) {
    override fun toString(): String = "ForgeHttpRequest($method, $url)"
}

data class ForgeHttpResponse(
    val status: Int,
    val headers: Map<String, List<String>> = emptyMap(),
    val body: String = "",
    val truncated: Boolean = false,
)

/** Seam for contract tests; production uses [JdkForgeHttpClient]. */
interface ForgeTransport {
    suspend fun send(request: ForgeHttpRequest): ForgeHttpResponse
}

data class ForgeHttpLimits(
    val connectTimeoutMs: Long = 10_000,
    val requestTimeoutMs: Long = 20_000,
    val maxResponseBytes: Int = 1_000_000,
    val maxRequestBodyBytes: Int = 256 * 1_024,
)

/**
 * JDK HttpClient implementation.
 *
 * - HTTPS only; the API client resolves URLs from a fixed provider base.
 * - Redirects are never followed, so credentials cannot cross hosts.
 * - Response bodies are bounded; oversized bodies are truncated and flagged.
 * - Cancelling the coroutine cancels the in-flight request.
 */
class JdkForgeHttpClient(
    private val limits: ForgeHttpLimits = ForgeHttpLimits(),
) : ForgeTransport, AutoCloseable {
    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofMillis(limits.connectTimeoutMs.coerceAtLeast(1)))
        .followRedirects(HttpClient.Redirect.NEVER)
        .version(HttpClient.Version.HTTP_2)
        .build()

    override suspend fun send(request: ForgeHttpRequest): ForgeHttpResponse {
        require(request.url.startsWith("https://", ignoreCase = true)) {
            "Only HTTPS provider requests are allowed"
        }
        require(request.method.uppercase() in ALLOWED_METHODS) {
            "Unsupported HTTP method"
        }
        val body = request.body
        if (body != null) {
            require(body.toByteArray(Charsets.UTF_8).size <= limits.maxRequestBodyBytes) {
                "Request body is too large"
            }
        }

        val builder = HttpRequest.newBuilder(URI.create(request.url))
            .timeout(Duration.ofMillis(limits.requestTimeoutMs.coerceAtLeast(1)))
        if (body == null) {
            builder.method(request.method.uppercase(), HttpRequest.BodyPublishers.noBody())
        } else {
            builder.method(
                request.method.uppercase(),
                HttpRequest.BodyPublishers.ofString(body, Charsets.UTF_8),
            )
        }
        request.headers.forEach { (name, value) ->
            if (name.isNotBlank() && value.isNotBlank()) builder.header(name, value)
        }

        val future = client.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofInputStream())
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { future.cancel(true) }
            future.whenComplete { response, error ->
                if (error != null) {
                    if (continuation.isActive) continuation.resumeWithException(unwrap(error))
                    return@whenComplete
                }
                try {
                    val (text, truncated) = response.body().use {
                        readLimited(it, limits.maxResponseBytes)
                    }
                    val headers = response.headers().map().mapKeys { it.key.lowercase() }
                    if (continuation.isActive) {
                        continuation.resume(
                            ForgeHttpResponse(
                                status = response.statusCode(),
                                headers = headers,
                                body = text,
                                truncated = truncated,
                            ),
                        )
                    }
                } catch (failure: Throwable) {
                    if (continuation.isActive) continuation.resumeWithException(failure)
                }
            }
        }
    }

    override fun close() {
        client.close()
    }

    private fun unwrap(error: Throwable): Throwable = when (error) {
        is CompletionException, is ExecutionException -> error.cause ?: error
        else -> error
    }

    private fun readLimited(input: InputStream, limit: Int): Pair<String, Boolean> {
        val max = limit.coerceAtLeast(1)
        val output = ByteArrayOutputStream()
        val chunk = ByteArray(8 * 1_024)
        var total = 0
        var truncated = false
        while (true) {
            val read = input.read(chunk)
            if (read < 0) break
            val room = max - total
            if (room <= 0) {
                truncated = true
                break
            }
            val accepted = minOf(read, room)
            output.write(chunk, 0, accepted)
            total += accepted
            if (accepted < read) {
                truncated = true
                break
            }
        }
        return String(output.toByteArray(), Charsets.UTF_8) to truncated
    }

    private companion object {
        val ALLOWED_METHODS = setOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD")
    }
}
