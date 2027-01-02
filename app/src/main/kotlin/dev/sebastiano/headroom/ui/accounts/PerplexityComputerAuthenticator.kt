package dev.sebastiano.headroom.ui.accounts

import android.content.Context
import android.content.Intent
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.net.toUri
import dev.sebastiano.headroom.auth.AuthHttpClient
import dev.sebastiano.headroom.auth.ExternalProviderAuthenticator
import dev.sebastiano.headroom.auth.KtorAuthHttpClient
import dev.sebastiano.headroom.auth.McpOAuthBrowserSession
import dev.sebastiano.headroom.auth.McpOAuthClient
import dev.sebastiano.headroom.model.ProviderId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Android Custom Tabs adapter for Perplexity Computer's MCP OAuth flow.
 *
 * The loopback server and OAuth transaction remain owned by core/auth. This class only launches the
 * system browser and returns the resulting credential to the external account lifecycle.
 */
internal class PerplexityComputerAuthenticator(
    context: Context,
    private val http: AuthHttpClient = KtorAuthHttpClient(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ExternalProviderAuthenticator {
    private val appContext = context.applicationContext

    override suspend fun authenticate(accountId: String) =
        withContext(ioDispatcher) {
            val client =
                McpOAuthClient(
                    http = http,
                    providerId = PROVIDER_ID,
                )
            val session =
                McpOAuthBrowserSession.start(
                    client = client,
                    accountId = accountId,
                    returnUrl = RETURN_URL,
                )
            try {
                withContext(Dispatchers.Main.immediate) {
                    val customTab = CustomTabsIntent.Builder().build()
                    customTab.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    customTab.launchUrl(appContext, session.authorizeUrl.toUri())
                }
                session.awaitCredential()
            } finally {
                session.close()
            }
        }

    private companion object {
        val PROVIDER_ID = ProviderId("perplexity-computer")
        const val RETURN_URL = "headroom://signed-in"
    }
}
