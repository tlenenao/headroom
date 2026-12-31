package dev.sebastiano.headroom.ui.accounts

import android.net.Uri
import java.util.UUID

/**
 * The security and isolation policy for one provider's consumer-web sign-in.
 *
 * A profile is scoped to a Headroom account, never merely to a provider. The provider may opt into
 * JavaScript for its first-party application, but navigation remains HTTPS-only and host-allowlisted.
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
        val suffix =
            accountId
                ?.filter { it.isLetterOrDigit() || it == '-' }
                ?.takeIf { it.isNotEmpty() }
                ?: UUID.randomUUID().toString()
        return "$profilePrefix$suffix"
    }

    /** Rejects redirects, insecure schemes, non-standard ports and lookalike domains. */
    fun allows(uri: Uri): Boolean {
        val host = uri.host?.lowercase() ?: return false
        return uri.scheme == "https" &&
            (uri.port == -1 || uri.port == 443) &&
            allowedHosts.any { allowed ->
                val normalized = allowed.lowercase()
                host == normalized || host.endsWith(".$normalized")
            }
    }
}

/** First-party consumer Muse session; deliberately unrelated to Muse Code authentication. */
internal val MUSE_WEB_SESSION_POLICY =
    ProviderWebSessionPolicy(
        startUrl = "https://muse.ai",
        allowedHosts = setOf("muse.ai"),
        profilePrefix = "headroom-muse-",
        javaScriptEnabled = true,
        domStorageEnabled = true,
    )
