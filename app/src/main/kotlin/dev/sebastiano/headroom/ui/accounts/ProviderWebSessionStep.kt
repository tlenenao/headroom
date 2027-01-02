package dev.sebastiano.headroom.ui.accounts

import android.annotation.SuppressLint
import android.webkit.SslErrorHandler
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Configurable consumer-web sign-in surface. Every account receives its own AndroidX WebView
 * profile; the extracted session is handed to the caller for encrypted persistence.
 *
 * The component deliberately exposes no JavaScript bridge and never accepts SSL exceptions. Devices
 * without AndroidX WebKit's multi-profile runtime feature get a manual cookie fallback; they never
 * silently use the shared default WebView profile.
 */
@SuppressLint("RequiresFeature")
@Composable
internal fun ProviderWebSessionStep(
    policy: ProviderWebSessionPolicy,
    accountId: String?,
    body: String,
    submitLabel: String,
    invalidSessionMessage: String,
    sessionRejected: Boolean,
    manualBody: String,
    manualCookieLabel: String,
    manualSubmitLabel: String,
    manualRejectedMessage: String,
    onSession: (String) -> Unit,
    modifier: Modifier = Modifier,
    validateSession: (String) -> Boolean = { it.isNotBlank() },
) {
    val supportsMultiProfile = remember {
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
    }
    if (!supportsMultiProfile) {
        var manualCookie by remember(accountId) { mutableStateOf("") }
        Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(text = manualBody, style = MaterialTheme.typography.bodyLarge)
            OutlinedTextField(
                value = manualCookie,
                onValueChange = { manualCookie = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(manualCookieLabel) },
                singleLine = true,
            )
            if (sessionRejected) {
                Text(text = manualRejectedMessage, color = MaterialTheme.colorScheme.error)
            }
            Button(
                onClick = {
                    val cookie = manualCookie.trim()
                    if (validateSession(cookie)) onSession(cookie)
                },
                enabled = manualCookie.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(manualSubmitLabel)
            }
        }
        return
    }

    val profileName = remember(policy.profilePrefix, accountId) { policy.profileName(accountId) }
    // A changed account must replace the AndroidView, not merely update the profile cleanup effect.
    // AndroidView's factory runs once per node; key(profileName) prevents a view from retaining
    // the previous account's profile when the account changes without leaving this screen.
    key(profileName) {
        // ProfileStore and all profile APIs are feature-gated. The check above must remain before
        // this call; ProfileStore.getInstance() throws when MULTI_PROFILE is unavailable.
        val profileStore = remember { ProfileStore.getInstance() }
        val profile = remember(profileName) { profileStore.getOrCreateProfile(profileName) }
        var webView by remember { mutableStateOf<WebView?>(null) }

        DisposableEffect(profile) {
            onDispose {
                profile.cookieManager.removeAllCookies { profile.cookieManager.flush() }
                profile.webStorage.deleteAllData()
            }
        }

        Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(text = body, style = MaterialTheme.typography.bodyLarge)
            AndroidView(
                factory = { context ->
                    WebView(context).also { view ->
                        WebViewCompat.setProfile(view, profileName)
                        // JavaScript is opt-in per provider. No bridge is exposed to page content.
                        @SuppressLint("SetJavaScriptEnabled")
                        fun configureSettings() {
                            view.settings.apply {
                                javaScriptEnabled = policy.javaScriptEnabled
                                domStorageEnabled = policy.domStorageEnabled
                                allowFileAccess = false
                                allowContentAccess = false
                                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            }
                        }
                        configureSettings()
                        view.webViewClient =
                            object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView,
                                    request: WebResourceRequest,
                                ): Boolean =
                                    !policy.allows(
                                        request.url.scheme,
                                        request.url.host,
                                        request.url.port,
                                    )

                                override fun shouldOverrideUrlLoading(
                                    view: WebView,
                                    url: String,
                                ): Boolean {
                                    val uri = url.toUri()
                                    return !policy.allows(uri.scheme, uri.host, uri.port)
                                }

                                @SuppressLint("WebViewClientOnReceivedSslError")
                                override fun onReceivedSslError(
                                    view: WebView,
                                    handler: SslErrorHandler,
                                    error: android.net.http.SslError,
                                ) {
                                    handler.cancel()
                                }
                            }
                        profile.webStorage.deleteAllData()
                        profile.cookieManager.removeAllCookies {
                            profile.cookieManager.flush()
                            view.post {
                                if (policy.allowsStartUrl()) view.loadUrl(policy.startUrl)
                            }
                        }
                        webView = view
                    }
                },
                modifier = Modifier.fillMaxWidth().height(420.dp),
                onRelease = { released ->
                    released.stopLoading()
                    released.clearCache(true)
                    released.clearHistory()
                    released.clearFormData()
                    released.destroy()
                    if (webView === released) webView = null
                },
            )
            if (sessionRejected) {
                Text(text = invalidSessionMessage, color = MaterialTheme.colorScheme.error)
            }
            Button(
                onClick = {
                    val cookie =
                        webView
                            ?.let {
                                WebViewCompat.getProfile(it)
                                    .cookieManager
                                    .getCookie(policy.startUrl)
                            }
                            .orEmpty()
                    if (validateSession(cookie)) onSession(cookie)
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(submitLabel)
            }
        }
    }
}

private fun ProviderWebSessionPolicy.allowsStartUrl(): Boolean {
    val uri = startUrl.toUri()
    return allows(uri.scheme, uri.host, uri.port)
}
