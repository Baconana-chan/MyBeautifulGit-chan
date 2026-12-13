package org.baconana.mybeautifulgit_chan.forge

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeError
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeErrorKind
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeOutcome

/**
 * Provider JSON access without compiler-generated serializers.
 *
 * The project uses kotlinx.serialization without the compiler plugin, so the
 * foundation parses into [JsonElement] and adapters read nullable fields
 * explicitly. A malformed body is a typed failure, never an exception in UI.
 */
object ForgeJson {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = false
        explicitNulls = false
    }

    fun parse(body: String): ForgeOutcome<JsonElement> =
        runCatching { json.parseToJsonElement(body) }
            .fold(
                onSuccess = { ForgeOutcome.Success(it) },
                onFailure = { ForgeOutcome.Failure(malformed()) },
            )

    fun parseObject(body: String): ForgeOutcome<JsonObject> =
        when (val parsed = parse(body)) {
            is ForgeOutcome.Success -> {
                val value = parsed.value as? JsonObject
                if (value == null) ForgeOutcome.Failure(malformed()) else ForgeOutcome.Success(value)
            }

            is ForgeOutcome.Failure -> ForgeOutcome.Failure(parsed.error)
        }

    private fun malformed() = ForgeError(
        kind = ForgeErrorKind.Malformed,
        message = "Provider response is not valid JSON",
        detail = "Malformed provider response",
    )
}
