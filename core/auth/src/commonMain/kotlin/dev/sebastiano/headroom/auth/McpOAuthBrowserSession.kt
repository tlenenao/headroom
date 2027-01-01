package dev.sebastiano.headroom.auth

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

/**
 * A Perplexity-style MCP OAuth transaction backed by Headroom's loopback listener.
 *
 * Android opens [authorizeUrl] in its browser/Custom Tab, then calls [awaitCredential] while the
 * listener receives the provider redirect. The callback is validated by the listener before the
 * authorization code is exchanged.
 */
public class McpOAuthBrowserSession internal constructor(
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
     * The app is brought to the foreground before token exchange to avoid Android background
     * network restrictions.
     */
    public suspend fun awaitCredential(): ExternalStoredCredential =
        try {
            val callback = server.awaitCallback(authorization.state)
            callback.use {
                if (callback.isNavigation) {
                    withContext(ioDispatcher) { callback.respond(CallbackPage.redirect(returnUrl)) }
                } else {
                    withContext(ioDispatcher) { callback.respond(CallbackPage.returnToApp(returnUrl)) }
                    bringAppToFront()
                }
                authorization.exchange(
                    code = callback.code,
                    returnedState = callback.params["state"].orEmpty(),
                )
            }
        } finally {
            close()
        }

    override fun close() {
        server.close()
    }

    public companion object {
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
        ): McpOAuthBrowserSession = withContext(ioDispatcher) {
            require(returnUrl.startsWith("headroom://")) {
                "A Headroom return URL is required for Android browser sign-in"
            }
            val server = LoopbackServer.start(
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
            } catch (failure: Throwable) {
                server.close()
                throw failure
            }
        }
    }
}
