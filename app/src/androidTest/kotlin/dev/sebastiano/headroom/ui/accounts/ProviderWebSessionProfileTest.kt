package dev.sebastiano.headroom.ui.accounts

import android.annotation.SuppressLint
import android.app.Instrumentation
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProviderWebSessionProfileTest {
    @SuppressLint("RequiresFeature")
    @Test
    fun accountProfilesIsolateCookiesAndCleanupOnlyTheirOwnPrefix() {
        assertTrue(
            "The CI WebView provider must support AndroidX MULTI_PROFILE",
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE),
        )

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val suffix = UUID.randomUUID().toString().replace("-", "")
        val isolatedPrefix = "headroom-ci-$suffix-"
        val isolatedName = isolatedPrefix + "account-a"
        val retainedName = "headroom-retained-$suffix-account-b"
        lateinit var isolatedCookieManager: CookieManager
        lateinit var retainedCookieManager: CookieManager
        lateinit var webView: WebView

        instrumentation.runOnMainSync {
            val store = ProfileStore.getInstance()
            isolatedCookieManager = store.getOrCreateProfile(isolatedName).cookieManager
            retainedCookieManager = store.getOrCreateProfile(retainedName).cookieManager
            webView = WebView(instrumentation.targetContext)
            WebViewCompat.setProfile(webView, isolatedName)
        }

        try {
            setCookie(instrumentation, isolatedCookieManager, "account-a")
            setCookie(instrumentation, retainedCookieManager, "account-b")

            assertEquals("session=account-a", isolatedCookieManager.getCookie(TEST_URL))
            assertEquals("session=account-b", retainedCookieManager.getCookie(TEST_URL))
            instrumentation.runOnMainSync {
                assertEquals(
                    "session=account-a",
                    WebViewCompat.getProfile(webView).cookieManager.getCookie(TEST_URL),
                )
            }

            instrumentation.runOnMainSync {
                webView.stopLoading()
                webView.destroy()
                clearStaleProviderWebProfiles(isolatedPrefix)
            }
            awaitCookie(isolatedCookieManager, expected = null)
            assertEquals("session=account-b", retainedCookieManager.getCookie(TEST_URL))
        } finally {
            instrumentation.runOnMainSync {
                try {
                    webView.destroy()
                } catch (_: RuntimeException) {
                    // The WebView may already have been destroyed by the successful path.
                }
                clearStaleProviderWebProfiles(isolatedPrefix)
            }
        }
    }

    private fun setCookie(
        instrumentation: Instrumentation,
        manager: CookieManager,
        value: String,
    ) {
        val completed = CountDownLatch(1)
        instrumentation.runOnMainSync {
            manager.setCookie(TEST_URL, "session=$value; Path=/; Secure") { completed.countDown() }
            manager.flush()
        }
        assertTrue("Cookie write did not complete", completed.await(5, TimeUnit.SECONDS))
    }

    private fun awaitCookie(manager: CookieManager, expected: String?) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            if (manager.getCookie(TEST_URL) == expected) return
            Thread.sleep(25)
        }
        assertEquals(expected, manager.getCookie(TEST_URL))
    }

    private companion object {
        const val TEST_URL = "https://muse.ai/"
    }
}
