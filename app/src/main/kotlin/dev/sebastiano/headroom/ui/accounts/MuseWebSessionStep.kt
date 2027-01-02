package dev.sebastiano.headroom.ui.accounts

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.sebastiano.headroom.R
import dev.sebastiano.headroom.signin.SignInState

/** Clears provider profiles left by an interrupted sign-in before the next app session begins. */
internal fun clearStaleMuseWebProfiles() =
    clearStaleProviderWebProfiles(MUSE_WEB_SESSION_POLICY.profilePrefix)

/** Shared cleanup for every provider that opts into isolated AndroidX WebView profiles. */
internal fun clearStaleProviderWebProfiles(profilePrefix: String) {
    if (
        !androidx.webkit.WebViewFeature.isFeatureSupported(
            androidx.webkit.WebViewFeature.MULTI_PROFILE,
        )
    )
        return
    val store = androidx.webkit.ProfileStore.getInstance()
    store.allProfileNames
        .filter { it.startsWith(profilePrefix) }
        .forEach { name ->
            store.getProfile(name)?.let { profile ->
                profile.cookieManager.removeAllCookies { profile.cookieManager.flush() }
                profile.webStorage.deleteAllData()
            }
        }
}

/** Muse consumer-web sign-in adapter. Muse Code remains a separate provider and flow. */
@Composable
internal fun MuseWebSessionStep(
    state: SignInState.ApiKey,
    actions: AccountsActions,
    accountId: String?,
) {
    ProviderWebSessionStep(
        policy = MUSE_WEB_SESSION_POLICY,
        accountId = accountId,
        body = stringResource(R.string.muse_web_browser_body),
        submitLabel = stringResource(R.string.muse_web_browser_use_session),
        invalidSessionMessage = stringResource(R.string.muse_web_browser_no_session),
        sessionRejected = state.keyRejected,
        manualBody = stringResource(R.string.muse_web_manual_cookie_body),
        manualCookieLabel = stringResource(R.string.muse_web_cookie_label),
        manualSubmitLabel = stringResource(R.string.muse_web_cookie_submit),
        manualRejectedMessage = stringResource(R.string.muse_web_cookie_rejected),
        validateSession = { it.isNotBlank() },
        onSession = actions.onSubmitApiKey,
    )
}
