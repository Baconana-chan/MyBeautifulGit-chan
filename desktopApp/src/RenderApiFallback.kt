package org.baconana.mybeautifulgit_chan

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.baconana.mybeautifulgit_chan.platform.AppSettings
import org.jetbrains.skiko.SkikoProperties

/**
 * Remembers a working Skiko renderer after an automatic fallback.
 *
 * On Windows, Skiko tries DirectX 12 first. If the driver or session cannot create a device, it
 * falls back to OpenGL. The fallback is saved to settings and applied before the next start, so
 * the app does not repeat the failed DirectX 12 attempt.
 */
internal object RenderApiFallback {
    private const val RENDER_API_PROPERTY = "skiko.renderApi"
    private const val RENDER_API_ENV = "SKIKO_RENDER_API"
    private const val WINDOWS_DEFAULT_API = "DIRECT3D"
    private const val POLL_STEP_MS = 100L
    private const val POLL_COUNT = 100
    private val WINDOWS_RENDER_APIS = setOf(
        "DIRECT3D",
        "OPENGL",
        "ANGLE",
        "SOFTWARE_FAST",
        "SOFTWARE_COMPAT",
    )
    // Skiko rejects OPENGL on Windows ARM64; the other values work on both architectures.
    private val WINDOWS_ARM_RENDER_APIS = setOf(
        "DIRECT3D",
        "ANGLE",
        "SOFTWARE_FAST",
        "SOFTWARE_COMPAT",
    )

    private var appliedFromSettings = false

    /** Must run before Compose creates its first window. */
    fun applySaved(settings: AppSettings) {
        if (!isWindows() || hasExplicitOverride()) return
        val saved = settings.loadRenderApiFallback() ?: return
        if (saved !in supportedWindowsApis()) return
        System.setProperty(RENDER_API_PROPERTY, saved)
        appliedFromSettings = true
    }

    /**
     * Watches the first window for a fallback. The setting is written only when the user did not
     * choose an API through [RENDER_API_PROPERTY] or [RENDER_API_ENV].
     */
    suspend fun remember(
        actualRenderApi: () -> String,
        settings: AppSettings,
    ) {
        if (!isWindows() || appliedFromSettings || hasExplicitOverride()) return
        val requested = runCatching { SkikoProperties.renderApi.name }.getOrNull() ?: return
        if (requested != WINDOWS_DEFAULT_API) return
        val supported = supportedWindowsApis()

        repeat(POLL_COUNT) {
            delay(POLL_STEP_MS)
            val actual = runCatching(actualRenderApi).getOrNull() ?: return
            if (actual.isBlank() || actual == requested || actual !in supported) {
                return@repeat
            }
            withContext(Dispatchers.IO) {
                settings.saveRenderApiFallback(actual)
            }
            return
        }
    }

    private fun hasExplicitOverride(): Boolean =
        !System.getProperty(RENDER_API_PROPERTY).isNullOrBlank() ||
            !System.getenv(RENDER_API_ENV).isNullOrBlank()

    private fun supportedWindowsApis(): Set<String> =
        if (isWindowsArm64()) WINDOWS_ARM_RENDER_APIS else WINDOWS_RENDER_APIS

    private fun isWindowsArm64(): Boolean {
        val arch = System.getProperty("os.arch").orEmpty()
        return arch.contains("arm64", ignoreCase = true) ||
            arch.contains("aarch64", ignoreCase = true)
    }

    private fun isWindows(): Boolean =
        System.getProperty("os.name").orEmpty().contains("Windows", ignoreCase = true)
}
