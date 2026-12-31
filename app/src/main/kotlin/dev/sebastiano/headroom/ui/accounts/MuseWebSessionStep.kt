package dev.sebastiano.headroom.ui.accounts

import android.annotation.SuppressLint
import android.net.Uri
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import dev.sebastiano.headroom.R
import dev.sebastiano.headroom.signin.SignInState
import java.util.UUID

private const val MUSE_ORIGIN = "https://muse.ai"

/** Clears cookies left by an interrupted sign-in before the next app session begins. */
internal fun clearStaleMuseWebProfiles() {
    if (
        !androidx.webkit.WebViewFeature.isFeatureSupported(
            androidx.webkit.WebViewFeature.MULTI_PROFILE,
        )
    ) return
    val store = ProfileStore.getInstance()
    store.allProfileNames
        .filter { it.startsWith("headroom-muse-") }
        .forEach { name ->
            store.getProfile(name)?.let { profile ->
                profile.cookieManager.removeAllCookies { profile.cookieManager.flush() }
                profile.webStorage.deleteAllData()
            }
        }
}

/**
 * A private, account-scoped WebView profile. Only Muse and its subdomains can load.
 * The cookie is copied into the encrypted credential store; the browser profile is cleared when
 * this step leaves composition.
 */
// The only call site is guarded by WebViewFeature.MULTI_PROFILE in ApiKeyStep. Lint cannot
// follow that feature check across the composable boundary, so suppress its interprocedural false
// positive here; clearStaleMuseWebProfiles performs its own local runtime check.
@SuppressLint("RequiresFeature")
@Composable
internal fun MuseWebSessionStep(
    state: SignInState.ApiKey,
    actions: AccountsActions,
    accountId: String?,
) {
    val profileName = remember(accountId) {
        val safeAccountId = accountId?.filter { it.isLetterOrDigit() || it == '-' }
        "headroom-muse-${safeAccountId ?: UUID.randomUUID()}"
    }
    val profileStore = remember { ProfileStore.getInstance() }
    val profile = remember(profileName) { profileStore.getOrCreateProfile(profileName) }
    val webViewRef = remember { mutableStateOf<WebView?>(null) }
    var webView by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(profile) {
        onDispose {
            webViewRef.value?.apply {
                stopLoading()
                clearCache(true)
                clearHistory()
                clearFormData()
                destroy()
            }
            profile.cookieManager.removeAllCookies { profile.cookieManager.flush() }
            profile.webStorage.deleteAllData()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = stringResource(R.string.muse_web_browser_body),
            style = MaterialTheme.typography.bodyLarge,
        )
        AndroidView(
            factory = { context ->
                WebView(context).also { view ->
                    WebViewCompat.setProfile(view, profileName)
                    // Muse's sign-in page is a JavaScript application. This WebView is
                    // restricted to HTTPS Muse origins, with file/content access disabled and
                    // no JavaScript bridge exposed to page content.
                    @SuppressLint("SetJavaScriptEnabled")
                    fun configureSettings() {
                        view.settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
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
                            ): Boolean = !request.url.isAllowedMuseUrl()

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
                        view.post { view.loadUrl(MUSE_ORIGIN) }
                    }
                    webViewRef.value = view
                    webView = view
                }
            },
            modifier = Modifier.fillMaxWidth().height(420.dp),
        )
        if (state.keyRejected) {
            Text(
                text = stringResource(R.string.muse_web_browser_no_session),
                color = MaterialTheme.colorScheme.error,
            )
        }
        Button(
            onClick = {
                val cookie =
                    webView?.let {
                        WebViewCompat.getProfile(it).cookieManager.getCookie(MUSE_ORIGIN)
                    }.orEmpty()
                actions.onSubmitApiKey(cookie)
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.muse_web_browser_use_session))
        }
    }
}

private fun Uri.isAllowedMuseUrl(): Boolean {
    val host = host ?: return false
    return scheme == "https" &&
        (port == -1 || port == 443) &&
        (host == "muse.ai" || host.endsWith(".muse.ai"))
}
