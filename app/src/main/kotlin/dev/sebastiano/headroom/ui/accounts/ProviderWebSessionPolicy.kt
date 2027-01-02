package dev.sebastiano.headroom.ui.accounts

import java.util.UUID

/**
 * The security and isolation policy for one provider's consumer-web sign-in.
 *
 * A profile is scoped to a Headroom account, never merely to a provider. The provider may opt into
 * JavaScript for its first-party application, but navigation remains HTTPS-only and
 * host-allowlisted.
 */
internal data class ProviderWebSessionPolicy(
    val startUrl: String,
    val allowedHosts: Set<String>,
    val profilePrefix: String,
    val javaScriptEnabled: Boolean = false,
    val domStorageEnabled: Boolean = false,
) {
    init {
        require(startUrl.startsWith("https://")) { "A web session must start over HTTPS" }
        require(allowedHosts.isNotEmpty()) { "At least one allowed host is required" }
        require(profilePrefix.matches(Regex("[a-z0-9-]+-"))) {
            "The profile prefix must be a stable, lowercase provider prefix"
        }
    }

    /** Stable across recompositions and restarts for an account; unique for a new sign-in. */
    fun profileName(accountId: String?): String {
        // Encode the complete identifier instead of sanitizing it: sanitization can map distinct
        // account IDs (for example "a/b" and "ab") to the same WebView profile.
        val suffix =
            accountId
                ?.takeIf { it.isNotEmpty() }
                ?.encodeToByteArray()
                ?.joinToString(separator = "") { byte ->
                    byte.toUByte().toString(16).padStart(2, '0')
                }
                ?.takeIf { it.isNotEmpty() } ?: UUID.randomUUID().toString()
        return "$profilePrefix$suffix"
    }

    /** Rejects redirects, insecure schemes, non-standard ports and lookalike domains. */
    fun allows(scheme: String?, host: String?, port: Int): Boolean {
        val normalizedHost = host?.lowercase() ?: return false
        return scheme == "https" &&
            (port == -1 || port == HTTPS_PORT) &&
            allowedHosts.any { allowed ->
                val normalizedAllowed = allowed.lowercase()
                normalizedHost == normalizedAllowed ||
                    normalizedHost.endsWith(".$normalizedAllowed")
            }
    }
}

private const val HTTPS_PORT = 443

/** First-party consumer Muse session; deliberately unrelated to Muse Code authentication. */
internal val MUSE_WEB_SESSION_POLICY =
    ProviderWebSessionPolicy(
        startUrl = "https://muse.ai",
        allowedHosts = setOf("muse.ai"),
        profilePrefix = "headroom-muse-",
        javaScriptEnabled = true,
        domStorageEnabled = true,
    )
