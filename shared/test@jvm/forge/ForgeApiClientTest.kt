package org.baconana.mybeautifulgit_chan.forge

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeConnection
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeConnectionState
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeErrorKind
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeOutcome
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeProviders
import org.baconana.mybeautifulgit_chan.domain.forge.errorOrNull
import org.baconana.mybeautifulgit_chan.domain.forge.staleOrNull
import org.baconana.mybeautifulgit_chan.domain.forge.valueOrNull

class ForgeApiClientTest {

    @Test
    fun `a github request authenticates, stays on the fixed origin and is cached`() = runBlocking {
        var clock = 1_000_000L
        val transport = FakeTransport { response(200, """{"login":"octocat"}""") }
        val client = api(transport) { clock }
        val connection = connection()

        val first = client.get(connection, TOKEN, "/user")
        assertNotNull(first.valueOrNull())
        assertEquals(1, transport.requests.size)

        val request = transport.requests.single()
        assertEquals("https://api.github.com/user", request.url)
        assertEquals("Bearer $TOKEN", request.headers["Authorization"])
        assertEquals(ForgeApiClient.USER_AGENT, request.headers["User-Agent"])
        assertEquals("2022-11-28", request.headers["X-GitHub-Api-Version"])
        assertFalse(request.url.contains(TOKEN))

        val second = client.get(connection, TOKEN, "/user")
        val cached = second as ForgeOutcome.Success
        assertTrue(cached.fromCache)
        assertEquals(1, transport.requests.size)
        assertTrue(second.isSuccess)
    }

    @Test
    fun `gitlab uses PRIVATE-TOKEN and its own api base`() = runBlocking {
        val transport = FakeTransport { response(200, "{}") }
        val client = api(transport) { 1_000_000L }
        val connection = connection(providerId = "gitlab", host = "gitlab.com")

        client.get(connection, TOKEN, "/user")

        val request = transport.requests.single()
        assertEquals("https://gitlab.com/api/v4/user", request.url)
        assertEquals(TOKEN, request.headers["PRIVATE-TOKEN"])
        assertNull(request.headers["Authorization"])
    }

    @Test
    fun `explicit refresh bypasses a fresh cache`() = runBlocking {
        var clock = 1_000_000L
        val transport = FakeTransport { response(200, "{}") }
        val client = api(transport) { clock }

        client.get(connection(), TOKEN, "/user")
        client.get(connection(), TOKEN, "/user", refresh = true)
        assertEquals(2, transport.requests.size)

        clock += 61_000
        client.get(connection(), TOKEN, "/user")
        assertEquals(3, transport.requests.size)
    }

    @Test
    fun `two accounts never share cached metadata`() = runBlocking {
        val transport = FakeTransport { response(200, "{}") }
        val client = api(transport) { 1_000_000L }

        client.get(connection(id = "c1"), TOKEN, "/user")
        client.get(connection(id = "c2"), "token-two", "/user")
        client.get(connection(id = "c1"), TOKEN, "/user")

        assertEquals(2, transport.requests.size)
    }

    @Test
    fun `401 requires a new sign-in and never serves stale data`() = runBlocking {
        var clock = 1_000_000L
        var responder: (ForgeHttpRequest) -> ForgeHttpResponse = { response(200, "old") }
        val transport = FakeTransport { responder(it) }
        val client = api(transport) { clock }

        client.get(connection(), TOKEN, "/user")
        clock += 120_000
        responder = { response(401, "Bad credentials") }

        val denied = client.get(connection(), TOKEN, "/user", refresh = true)
        val error = assertNotNull(denied.errorOrNull())
        assertEquals(ForgeErrorKind.Unauthorized, error.kind)
        assertTrue(error.requiresLogin)
        assertNull(denied.staleOrNull())
    }

    @Test
    fun `403 is rate limited only when the headers say so`() = runBlocking {
        var clock = 1_000_000L
        val transport = FakeTransport {
            response(
                403,
                "limited",
                mapOf(
                    "x-ratelimit-remaining" to listOf("0"),
                    "x-ratelimit-reset" to listOf("1100"),
                ),
            )
        }
        val client = api(transport) { clock }

        val limited = client.get(connection(), TOKEN, "/user", refresh = true)
        val error = assertNotNull(limited.errorOrNull())
        assertEquals(ForgeErrorKind.RateLimited, error.kind)
        assertTrue((error.retryAfterSeconds ?: 0) > 0)

        val refused = client.get(connection(), TOKEN, "/user", refresh = true)
        assertEquals(ForgeErrorKind.RateLimited, refused.errorOrNull()?.kind)
        assertEquals(1, transport.requests.size)

        val plain = api(FakeTransport { response(403, "private") }) { clock }
            .get(connection(), TOKEN, "/user", refresh = true)
        assertEquals(ForgeErrorKind.Forbidden, plain.errorOrNull()?.kind)
    }

    @Test
    fun `429 retry-after blocks the next request without a retry loop`() = runBlocking {
        val transport = FakeTransport {
            response(429, "slow down", mapOf("retry-after" to listOf("30")))
        }
        val client = api(transport) { 1_000_000L }

        val first = client.get(connection(), TOKEN, "/user", refresh = true)
        val error = assertNotNull(first.errorOrNull())
        assertEquals(ForgeErrorKind.RateLimited, error.kind)
        assertEquals(30L, error.retryAfterSeconds)

        val second = client.get(connection(), TOKEN, "/user", refresh = true)
        assertEquals(ForgeErrorKind.RateLimited, second.errorOrNull()?.kind)
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun `etag refresh sends validators and a 304 refreshes the cached payload`() = runBlocking {
        var clock = 1_000_000L
        val etag = "\"v1\""
        val modified = "Wed, 21 Oct 2015 07:28:00 GMT"
        var responder: (ForgeHttpRequest) -> ForgeHttpResponse = {
            response(
                200,
                "old",
                mapOf(
                    "ETag" to listOf(etag),
                    "Last-Modified" to listOf(modified),
                ),
            )
        }
        val transport = FakeTransport { responder(it) }
        val client = api(transport) { clock }

        client.get(connection(), TOKEN, "/user")
        clock += 61_000
        responder = { request ->
            assertEquals(etag, request.headers["If-None-Match"])
            assertEquals(modified, request.headers["If-Modified-Since"])
            response(304, "")
        }

        val refreshed = client.get(connection(), TOKEN, "/user", refresh = true)
        val success = refreshed as ForgeOutcome.Success
        assertEquals("old", success.value.body)
        assertTrue(success.fromCache)
        assertFalse(success.stale)
        assertEquals(clock, success.fetchedAtEpochMillis)
        assertEquals(2, transport.requests.size)

        // Revalidation makes the entry fresh again, so the next read is local.
        client.get(connection(), TOKEN, "/user")
        assertEquals(2, transport.requests.size)
    }

    @Test
    fun `a 304 without a cached body is a typed failure`() = runBlocking {
        val transport = FakeTransport { response(304, "") }
        val failed = api(transport) { 1_000_000L }
            .get(connection(), TOKEN, "/user", refresh = true)

        assertEquals(ForgeErrorKind.NotModified, failed.errorOrNull()?.kind)
        assertNull(failed.staleOrNull())
    }

    @Test
    fun `an expired cached body is revalidated instead of downloaded again`() = runBlocking {
        var clock = 1_000_000L
        var calls = 0
        val transport = FakeTransport {
            calls += 1
            when (calls) {
                1 -> response(200, "body", mapOf("ETag" to listOf("\"v2\"")))
                else -> response(304, "")
            }
        }
        val client = api(transport) { clock }

        client.get(connection(), TOKEN, "/user")
        clock += 120_000
        val refreshed = client.get(connection(), TOKEN, "/user")

        assertEquals("body", refreshed.valueOrNull()?.body)
        assertEquals(2, transport.requests.size)
        assertEquals("\"v2\"", transport.requests.last().headers["If-None-Match"])
    }

    @Test
    fun `server failure keeps the last successful payload as stale`() = runBlocking {
        var clock = 1_000_000L
        var responder: (ForgeHttpRequest) -> ForgeHttpResponse = { response(200, "old") }
        val transport = FakeTransport { responder(it) }
        val client = api(transport) { clock }

        client.get(connection(), TOKEN, "/user")
        clock += 120_000
        responder = { response(500, "boom") }

        val failed = client.get(connection(), TOKEN, "/user", refresh = true)
        assertEquals(ForgeErrorKind.Server, failed.errorOrNull()?.kind)
        assertEquals("old", failed.staleOrNull()?.body)
    }

    @Test
    fun `a network failure is offline and keeps stale data`() = runBlocking {
        var clock = 1_000_000L
        var responder: (ForgeHttpRequest) -> ForgeHttpResponse = { response(200, "old") }
        val transport = FakeTransport { responder(it) }
        val client = api(transport) { clock }

        client.get(connection(), TOKEN, "/user")
        clock += 120_000
        responder = { throw IOException("connection reset") }

        val failed = client.get(connection(), TOKEN, "/user", refresh = true)
        assertEquals(ForgeErrorKind.Offline, failed.errorOrNull()?.kind)
        assertEquals("old", failed.staleOrNull()?.body)
    }

    @Test
    fun `an offline guard skips the transport but still returns stale data`() = runBlocking {
        var clock = 1_000_000L
        var online = true
        val transport = FakeTransport { response(200, "cached") }
        val client = api(transport, online = { online }) { clock }

        client.get(connection(), TOKEN, "/user")
        clock += 120_000
        online = false

        val failed = client.get(connection(), TOKEN, "/user", refresh = true)
        assertEquals(ForgeErrorKind.Offline, failed.errorOrNull()?.kind)
        assertEquals("cached", failed.staleOrNull()?.body)
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun `redirects are refused instead of followed`() = runBlocking {
        val transport = FakeTransport {
            response(302, "", mapOf("location" to listOf("https://evil.example/steal")))
        }
        val client = api(transport) { 1_000_000L }

        val failed = client.get(connection(), TOKEN, "/user", refresh = true)
        assertEquals(ForgeErrorKind.Redirect, failed.errorOrNull()?.kind)
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun `404 409 and 422 map to distinct errors`() = runBlocking {
        val transport = FakeTransport { request ->
            when {
                request.url.endsWith("/missing") -> response(404, "{}")
                request.url.endsWith("/conflict") -> response(409, "{}")
                else -> response(422, """{"message":"Validation Failed"}""")
            }
        }
        val client = api(transport) { 1_000_000L }

        assertEquals(
            ForgeErrorKind.NotFound,
            client.get(connection(), TOKEN, "/missing", refresh = true).errorOrNull()?.kind,
        )
        assertEquals(
            ForgeErrorKind.Conflict,
            client.get(connection(), TOKEN, "/conflict", refresh = true).errorOrNull()?.kind,
        )
        assertEquals(
            ForgeErrorKind.Validation,
            client.get(connection(), TOKEN, "/invalid", refresh = true).errorOrNull()?.kind,
        )
    }

    @Test
    fun `disabled expired and unknown connections fail before any request`() = runBlocking {
        val transport = FakeTransport { response(200, "{}") }
        val client = api(transport) { 1_000_000L }

        assertEquals(
            ForgeErrorKind.Forbidden,
            client.get(connection(enabled = false), TOKEN, "/user").errorOrNull()?.kind,
        )
        assertEquals(
            ForgeErrorKind.Unauthorized,
            client.get(connection(state = ForgeConnectionState.Expired), TOKEN, "/user")
                .errorOrNull()?.kind,
        )
        assertEquals(
            ForgeErrorKind.InvalidRequest,
            client.get(connection(providerId = "unknown"), TOKEN, "/user").errorOrNull()?.kind,
        )
        assertEquals(
            ForgeErrorKind.Unauthorized,
            client.get(connection(), "  ", "/user").errorOrNull()?.kind,
        )
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `invalid paths cannot escape the provider origin`() = runBlocking {
        val transport = FakeTransport { response(200, "{}") }
        val client = api(transport) { 1_000_000L }

        assertEquals(
            ForgeErrorKind.InvalidRequest,
            client.get(connection(), TOKEN, "https://evil.example/user").errorOrNull()?.kind,
        )
        assertEquals(
            ForgeErrorKind.InvalidRequest,
            client.get(connection(), TOKEN, "//evil.example/user").errorOrNull()?.kind,
        )
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `error text is redacted and bounded`() = runBlocking {
        val token = "ghp_" + "a".repeat(30)
        val transport = FakeTransport {
            response(401, "bad $token " + "x".repeat(2_000))
        }
        val client = api(transport) { 1_000_000L }

        val failed = client.get(connection(), token, "/user", refresh = true)
        val detail = assertNotNull(failed.errorOrNull()?.detail)
        assertFalse(detail.contains("ghp_"))
        assertTrue(detail.contains("[redacted]"))
        assertTrue(detail.length <= 600)
    }

    @Test
    fun `a request never renders its authorization header`() {
        val request = ForgeHttpRequest(
            method = "GET",
            url = "https://api.github.com/user",
            headers = mapOf("Authorization" to "Bearer $TOKEN"),
        )
        assertFalse(request.toString().contains(TOKEN))
        assertFalse(request.toString().contains("Authorization"))
    }

    @Test
    fun `malformed json is a typed failure`() {
        val parsed = ForgeJson.parseObject("""{"broken":""")
        assertEquals(ForgeErrorKind.Malformed, parsed.errorOrNull()?.kind)
        assertNull(parsed.valueOrNull())

        val objectResult = ForgeJson.parseObject("""{"login":"octocat"}""")
        assertEquals("octocat", objectResult.valueOrNull()?.get("login").toString().trim('"'))
    }

    @Test
    fun `the rate limit parser accepts seconds and http dates`() {
        val now = 1_000_000L
        val parsed = ForgeRateLimits.parse(
            mapOf(
                "X-RateLimit-Limit" to listOf("60"),
                "X-RateLimit-Remaining" to listOf("0"),
                "X-RateLimit-Reset" to listOf("1100"),
                "Retry-After" to listOf("30"),
            ),
            now,
        )
        assertEquals(60, parsed?.limit)
        assertEquals(0, parsed?.remaining)
        assertEquals(1_100_000L, parsed?.resetAtEpochMillis)
        assertEquals(now + 30_000, parsed?.retryAtEpochMillis)

        val dated = ForgeRateLimits.parse(
            mapOf("Retry-After" to listOf("Wed, 21 Oct 2015 07:28:00 GMT")),
            now,
        )
        assertNotNull(dated?.retryAtEpochMillis)

        // GitLab omits the X- prefix on its rate-limit headers.
        val gitlab = ForgeRateLimits.parse(
            mapOf(
                "RateLimit-Limit" to listOf("600"),
                "RateLimit-Remaining" to listOf("0"),
                "RateLimit-Reset" to listOf("1200"),
            ),
            now,
        )
        assertEquals(600, gitlab?.limit)
        assertEquals(0, gitlab?.remaining)
        assertEquals(1_200_000L, gitlab?.resetAtEpochMillis)
    }

    @Test
    fun `endpoint resolution rejects foreign and non-https origins`() {
        assertEquals(
            "https://api.github.com/user",
            ForgeEndpoints.resolve(ForgeProviders.GitHub, "/user"),
        )
        assertEquals(
            "https://api.github.com/user?per_page=1",
            ForgeEndpoints.resolve(ForgeProviders.GitHub, "/user?per_page=1"),
        )
        assertNull(ForgeEndpoints.resolve(ForgeProviders.GitHub, "//evil.example/user"))
        assertNull(ForgeEndpoints.resolve(ForgeProviders.GitHub, "/user name"))
        assertNull(ForgeEndpoints.resolve(ForgeProviders.GitHub, "/user\n"))
        assertNull(ForgeEndpoints.resolve(ForgeProviders.GitHub, "user"))

        assertTrue(ForgeEndpoints.isAllowed(ForgeProviders.GitHub, "https://api.github.com/user"))
        assertFalse(ForgeEndpoints.isAllowed(ForgeProviders.GitHub, "http://api.github.com/user"))
        assertFalse(
            ForgeEndpoints.isAllowed(
                ForgeProviders.GitHub,
                "https://api.github.com.evil.example/user",
            ),
        )
    }

    @Test
    fun `cache expires fresh entries and keeps stale ones for a bounded window`() {
        var clock = 1_000L
        val cache = ForgeCache<String, String>(
            ttlMs = 1_000,
            staleTtlMs = 2_000,
            now = { clock },
        )

        cache.put("key", "value")
        assertEquals("value", cache.get("key")?.value)
        assertFalse(cache.get("key")!!.stale)

        clock += 1_500
        assertNull(cache.get("key"))
        val stale = assertNotNull(cache.get("key", allowStale = true))
        assertTrue(stale.stale)

        clock += 1_500
        assertNull(cache.get("key", allowStale = true))
    }

    @Test
    fun `the jdk transport rejects a non-https url before connecting`() {
        val client = JdkForgeHttpClient()
        try {
            var thrown: Throwable? = null
            runBlocking {
                try {
                    client.send(ForgeHttpRequest("GET", "http://localhost:8080/user"))
                } catch (failure: Throwable) {
                    thrown = failure
                }
            }
            assertTrue(thrown is IllegalArgumentException)
        } finally {
            client.close()
        }
    }

    private fun api(
        transport: ForgeTransport,
        online: () -> Boolean = { true },
        clock: () -> Long,
    ): ForgeApiClient = ForgeApiClient(
        transport = transport,
        cache = ForgeCache(ttlMs = 60_000, now = clock),
        rateLimiter = ForgeRateLimiter(now = clock),
        now = clock,
        networkAvailable = online,
    )

    private fun connection(
        id: String = "c1",
        providerId: String = "github",
        host: String = "github.com",
        enabled: Boolean = true,
        state: ForgeConnectionState = ForgeConnectionState.Verified,
    ) = ForgeConnection(
        id = id,
        providerId = providerId,
        host = host,
        account = "octocat",
        credentialKey = "$providerId/$host/$id",
        enabled = enabled,
        state = state,
    )

    private fun response(
        status: Int,
        body: String,
        headers: Map<String, List<String>> = emptyMap(),
    ) = ForgeHttpResponse(status = status, headers = headers, body = body)

    private class FakeTransport(
        private val responder: (ForgeHttpRequest) -> ForgeHttpResponse,
    ) : ForgeTransport {
        val requests = mutableListOf<ForgeHttpRequest>()

        override suspend fun send(request: ForgeHttpRequest): ForgeHttpResponse {
            requests += request
            return responder(request)
        }
    }

    private companion object {
        const val TOKEN = "ghp_123456789012345678901234567890123456"
    }
}
