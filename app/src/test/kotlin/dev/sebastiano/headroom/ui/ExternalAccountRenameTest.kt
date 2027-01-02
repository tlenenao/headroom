package dev.sebastiano.headroom.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import dev.sebastiano.headroom.ExternalAccountsAccess
import dev.sebastiano.headroom.designsystem.HeadroomTheme
import dev.sebastiano.headroom.model.ExternalAccount
import dev.sebastiano.headroom.model.ExternalAccountState
import dev.sebastiano.headroom.model.ProviderId
import dev.sebastiano.headroom.ui.detail.ExternalAccountActions
import dev.sebastiano.headroom.ui.overview.OVERVIEW_LIST_TAG
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val DIALOG_MILLIS = 500L

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExternalAccountRenameTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `renaming an external account from its detail saves the name`() {
        val renames = mutableListOf<Pair<String, String?>>()
        val account =
            ExternalAccountState(
                ExternalAccount("ext-1", ProviderId("acme"), "sam@example.com", "Work"),
                snapshot = null,
                lastError = null,
            )
        val graph =
            testGraph(
                rule.activity,
                external =
                    ExternalAccountsAccess(
                        states = MutableStateFlow(listOf(account)),
                        actions =
                            ExternalAccountActions(
                                rename = { id, name -> renames += id to name },
                            ),
                    ),
            )
        rule.setContent { HeadroomTheme(dynamicColor = false) { HeadroomApp(graph) } }

        val card = "external-account-ext-1"
        rule.onNodeWithTag(OVERVIEW_LIST_TAG).performScrollToNode(hasTestTag(card))
        rule.onNodeWithTag(card).performClick()
        // A text field in a dialog keeps Robolectric busy, so the clock moves by hand from here.
        // The
        // field already holds the current name.
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        rule.onNodeWithText("Rename").performClick()
        rule.mainClock.advanceTimeBy(DIALOG_MILLIS)
        rule.onNodeWithText("Save").performClick()
        rule.mainClock.advanceTimeBy(DIALOG_MILLIS)

        assertEquals(listOf<Pair<String, String?>>("ext-1" to "Work"), renames)
    }
}
