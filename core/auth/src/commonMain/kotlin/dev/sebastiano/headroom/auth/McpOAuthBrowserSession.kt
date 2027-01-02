// `kotlinx.coroutines.IO` is needed by the Kotlin/Native targets; detekt's JVM pass reports it
// as unused.
@file:Suppress("UnusedImport")

package dev.sebastiano.headroom.auth

import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * A Perplexity-style MCP OAuth transaction backed by Headroom's loopback listener.
 *
 * Android opens [authorizeUrl] in its browser/Custom Tab, then calls [awaitCredential] while the
 * listener receives the provider redirect. The callback is validated by the listener before the
 * authorization code is exchanged.
 */
public class McpOAuthBrowserSession
internal constructor(
    private val server: LoopbackServer,
    private val authorization: McpOAuthAuthorization,
    private val returnUrl: String,
    private val ioDispatcher: CoroutineDispatcher,
    private val bringAppToFront: () -> Unit,
) : AutoCloseable {
    /** Open this URL in the Android browser or Custom Tab. */
    public val authorizeUrl: String
        get() = authorization.authorizeUrl

    /** Exact registered redirect URI; useful for diagnostics and OAuth support. */
    public val redirectUri: String = server.redirectUri("127.0.0.1")

    /**
     * Waits for the validated loopback callback, returns to Headroom, then exchanges the code.
     * Android may suspend app networking while the browser is foregrounded. A short bounded retry
     * therefore bridges the hand-off after the callback page returns to Headroom.
     */
    public suspend fun awaitCredential(): ExternalStoredCredential =
        try {
            val callback = server.awaitCallback(authorization.state)
            callback.use {
                if (callback.isNavigation) {
                    withContext(ioDispatcher) { callback.respond(CallbackPage.redirect(returnUrl)) }
                } else {
                    withContext(ioDispatcher) {
                        callback.respond(CallbackPage.returnToApp(returnUrl))
                    }
                    bringAppToFront()
                }
                exchangeAfterBrowserReturn(callback.code, callback.params["state"].orEmpty())
            }
        } finally {
            close()
        }

    private suspend fun exchangeAfterBrowserReturn(
        code: String,
        returnedState: String,
    ): ExternalStoredCredential {
        var lastNetworkFailure: AuthException.Network? = null
        repeat(EXCHANGE_RETRIES) { attempt ->
            if (attempt > 0) delay(EXCHANGE_RETRY_DELAY)
            try {
                return authorization.exchange(code, returnedState)
            } catch (failure: AuthException.Network) {
                lastNetworkFailure = failure
            }
        }
        throw checkNotNull(lastNetworkFailure)
    }

    override fun close() {
        server.close()
    }

    public companion object {
        private val EXCHANGE_RETRY_DELAY = 2.seconds
        private const val EXCHANGE_RETRIES = 300

        /**
         * Binds an IPv4 loopback listener first so its exact URI can be registered with the OAuth
         * server. The server is closed if discovery or registration fails.
         */
        public suspend fun start(
            client: McpOAuthClient,
            accountId: String,
            returnUrl: String,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
            bringAppToFront: () -> Unit = {},
        ): McpOAuthBrowserSession =
            withContext(ioDispatcher) {
                require(returnUrl.startsWith("headroom://")) {
                    "A Headroom return URL is required for Android browser sign-in"
                }
                val server =
                    LoopbackServer.start(
                        config = LoopbackConfig(),
                        expectedState = null,
                        returnUrl = returnUrl,
                        ioDispatcher = ioDispatcher,
                    )
                try {
                    val redirectUri = server.redirectUri("127.0.0.1")
                    val authorization = client.prepare(accountId, redirectUri)
                    McpOAuthBrowserSession(
                        server = server,
                        authorization = authorization,
                        returnUrl = returnUrl,
                        ioDispatcher = ioDispatcher,
                        bringAppToFront = bringAppToFront,
                    )
                } catch (
                    // Closes the listener whatever failed, then rethrows.
                    @Suppress("TooGenericExceptionCaught") failure: Throwable,) {
                    server.close()
                    throw failure
                }
            }
    }
}
