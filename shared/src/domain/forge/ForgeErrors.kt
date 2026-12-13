package org.baconana.mybeautifulgit_chan.domain.forge

/**
 * Stable, provider-agnostic failure classes. The UI maps these to localized
 * text; the provider layer never invents permissions from a missing response.
 */
enum class ForgeErrorKind {
    Unauthorized,
    Forbidden,
    NotFound,
    Conflict,
    Validation,
    RateLimited,
    NotModified,
    Redirect,
    Server,
    Network,
    Offline,
    Timeout,
    Malformed,
    InvalidRequest,
}

/**
 * Rate-limit state of one provider account.
 *
 * [resetAtEpochMillis] is GitHub's `X-RateLimit-Reset` (or GitLab's
 * `ratelimit-reset`) converted from seconds; [retryAtEpochMillis] comes from
 * `Retry-After`, numeric or HTTP-date. Both may be absent in a malformed
 * response, in which case [DEFAULT_BLOCK_MS] keeps the client from hammering.
 */
data class ForgeRateLimit(
    val limit: Int? = null,
    val remaining: Int? = null,
    val resetAtEpochMillis: Long? = null,
    val retryAtEpochMillis: Long? = null,
) {
    /** Absolute time until which new requests should be refused, or null. */
    fun blockedUntil(nowEpochMillis: Long): Long? {
        val retry = retryAtEpochMillis?.takeIf { it > nowEpochMillis }
        if (retry != null) return retry
        if (remaining == null || remaining > 0) return null
        val reset = resetAtEpochMillis
        return when {
            reset == null -> nowEpochMillis + DEFAULT_BLOCK_MS
            reset > nowEpochMillis -> reset
            else -> null
        }
    }

    companion object {
        const val DEFAULT_BLOCK_MS: Long = 60_000
    }
}

/**
 * One provider failure. [detail] is a redacted, size-limited excerpt of the
 * response, never a request header and never an unredacted token.
 */
data class ForgeError(
    val kind: ForgeErrorKind,
    val message: String,
    val statusCode: Int? = null,
    val detail: String? = null,
    val rateLimit: ForgeRateLimit? = null,
    val retryAfterSeconds: Long? = null,
) {
    val requiresLogin: Boolean get() = kind == ForgeErrorKind.Unauthorized

    val retryable: Boolean
        get() = kind in RETRYABLE

    companion object {
        private val RETRYABLE = setOf(
            ForgeErrorKind.RateLimited,
            ForgeErrorKind.Server,
            ForgeErrorKind.Network,
            ForgeErrorKind.Offline,
            ForgeErrorKind.Timeout,
        )
    }
}

/**
 * Success carries the data and its origin; a failure may still carry a stale
 * value so an offline UI can show "last known" instead of an empty panel.
 */
sealed interface ForgeOutcome<out T> {
    data class Success<T>(
        val value: T,
        val fromCache: Boolean = false,
        val stale: Boolean = false,
        val fetchedAtEpochMillis: Long = 0,
        val rateLimit: ForgeRateLimit? = null,
    ) : ForgeOutcome<T>

    data class Failure<out T>(
        val error: ForgeError,
        val staleValue: T? = null,
    ) : ForgeOutcome<T>

    val isSuccess: Boolean get() = this is Success
}

fun <T> ForgeOutcome<T>.valueOrNull(): T? = when (this) {
    is ForgeOutcome.Success -> value
    is ForgeOutcome.Failure -> null
}

fun <T> ForgeOutcome<T>.errorOrNull(): ForgeError? = when (this) {
    is ForgeOutcome.Success -> null
    is ForgeOutcome.Failure -> error
}

fun <T> ForgeOutcome<T>.staleOrNull(): T? = when (this) {
    is ForgeOutcome.Success -> null
    is ForgeOutcome.Failure -> staleValue
}

private const val MAX_ERROR_DETAIL_CHARS = 600

private val SECRET_PATTERNS = listOf(
    Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]{4,}"""),
    Regex("""(?i)\bPRIVATE-TOKEN\s*[:=]\s*[A-Za-z0-9._~+/=-]{4,}"""),
    Regex("""\bgh[pousr]_[A-Za-z0-9]{20,}\b"""),
    Regex("""\bgithub_pat_[A-Za-z0-9_]{20,}\b"""),
    Regex("""\bglpat-[A-Za-z0-9_-]{10,}\b"""),
    Regex("""(?i)\b(access_token|refresh_token|client_secret)\s*[:=]\s*"?[^\s",}&]+"""),
)

private val CONTROL_CHARS = Regex("""[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F]""")

/** Removes token-shaped values before text can reach a log, toast or settings file. */
fun redactForgeText(text: String): String {
    var result = text
    SECRET_PATTERNS.forEach { pattern -> result = pattern.replace(result, "[redacted]") }
    return CONTROL_CHARS.replace(result, " ")
}

/** Maps an HTTP status to the domain error shown to the user. */
fun forgeErrorFromStatus(
    status: Int,
    body: String,
    rateLimit: ForgeRateLimit? = null,
    nowEpochMillis: Long = 0L,
): ForgeError {
    val detail = redactForgeText(body)
        .trim()
        .take(MAX_ERROR_DETAIL_CHARS)
        .ifBlank { null }
    val blockedUntil = rateLimit?.blockedUntil(nowEpochMillis)
    val retryAfterSeconds = blockedUntil?.let {
        ((it - nowEpochMillis + 999) / 1000).coerceAtLeast(1)
    }

    fun error(
        kind: ForgeErrorKind,
        message: String,
        withLimit: Boolean = false,
    ) = ForgeError(
        kind = kind,
        message = message,
        statusCode = status,
        detail = detail,
        rateLimit = if (withLimit) rateLimit else null,
        retryAfterSeconds = if (withLimit) retryAfterSeconds else null,
    )

    return when {
        status == 401 -> error(ForgeErrorKind.Unauthorized, "Sign-in required")
        status == 403 && blockedUntil != null ->
            error(ForgeErrorKind.RateLimited, "Rate limit exceeded", withLimit = true)
        status == 403 -> error(ForgeErrorKind.Forbidden, "Access denied")
        status == 404 -> error(ForgeErrorKind.NotFound, "Not found")
        status == 409 -> error(ForgeErrorKind.Conflict, "Conflict")
        status == 422 -> error(ForgeErrorKind.Validation, "Request was rejected")
        status == 429 ->
            error(ForgeErrorKind.RateLimited, "Rate limit exceeded", withLimit = true)
        status == 304 ->
            error(ForgeErrorKind.NotModified, "Not modified", withLimit = true)
        status in 300..399 -> error(ForgeErrorKind.Redirect, "Redirect refused")
        status in 500..599 -> error(ForgeErrorKind.Server, "Provider is unavailable")
        else -> error(ForgeErrorKind.InvalidRequest, "Unexpected response")
    }
}
