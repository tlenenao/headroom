package dev.sebastiano.headroom.data.reset

import dev.sebastiano.headroom.model.DemoData
import dev.sebastiano.headroom.model.ExternalAccount
import dev.sebastiano.headroom.model.ExternalAccountState
import dev.sebastiano.headroom.model.ExternalQuotaSnapshot
import dev.sebastiano.headroom.model.ProviderId
import dev.sebastiano.headroom.model.QuotaErrorKind
import dev.sebastiano.headroom.model.QuotaWindow
import dev.sebastiano.headroom.model.WindowKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class ResetAlarmPlannerTest {
    private val now = Instant.parse("2026-09-27T12:32:00Z")
    private val accounts = DemoData.accounts(now)

    private val defaults = { _: String, window: QuotaWindow -> window.kind.name == "Weekly" }

    @Test
    fun `plans one alarm per enabled weekly window ten seconds after the reset`() {
        val alarms = ResetAlarmPlanner.plan(accounts, now, isEnabled = defaults)
        val grok = alarms.single { it.accountId == "demo-grok" }
        assertEquals("weekly", grok.windowId)
        assertEquals(now.plus(928.minutes) + 10.seconds, grok.triggerAt)
        assertEquals(88.0, grok.usedBefore)
        // Claude has two weekly windows, Codex one, Grok one; Copilot is monthly and off by
        // default.
        assertEquals(4, alarms.size)
    }

    @Test
    fun `an account whose sign-in expired gets no alarm as its data is stale`() {
        val expired = accounts.map {
            if (it.account.id == "demo-grok") it.copy(lastError = QuotaErrorKind.Auth) else it
        }
        val alarms = ResetAlarmPlanner.plan(expired, now, isEnabled = defaults)
        assertEquals(false, alarms.any { it.accountId == "demo-grok" })
        assertEquals(3, alarms.size)
    }

    @Test
    fun `disabled windows get no alarm`() {
        val alarms =
            ResetAlarmPlanner.plan(accounts, now) { accountId, _ -> accountId == "demo-codex" }
        assertEquals(listOf("demo-codex"), alarms.map { it.accountId })
    }

    @Test
    fun `session windows never get an alarm even when enabled`() {
        val alarms = ResetAlarmPlanner.plan(accounts, now) { _, _ -> true }
        assertEquals(false, alarms.any { it.windowId == "five_hour" || it.windowId == "primary" })
        // Monthly Copilot is allowed once the user enables it.
        assertEquals(true, alarms.any { it.accountId == "demo-copilot" })
    }

    @Test
    fun `credits and unknown windows never get an alarm even when enabled`() {
        val claude = accounts.first { it.account.id == "demo-claude" }
        val weekly = claude.snapshot!!.windows.first { it.id == "seven_day" }
        val credit =
            weekly.copy(
                id = "iguana_necktie",
                kind = WindowKind.Credit,
                resetsAt = null,
                expiresAt = now.plus(30.days),
            )
        val unknown = weekly.copy(id = "nimbus_quill", isRecognised = false)
        val withExtras =
            claude.copy(
                snapshot =
                    claude.snapshot!!.copy(windows = claude.snapshot!!.windows + credit + unknown),
            )

        val alarms = ResetAlarmPlanner.plan(listOf(withExtras), now) { _, _ -> true }

        assertEquals(false, alarms.any { it.windowId == "iguana_necktie" })
        assertEquals(false, alarms.any { it.windowId == "nimbus_quill" })
        assertEquals(true, alarms.any { it.windowId == "seven_day" })
    }

    @Test
    fun `windows whose reset is in the past get no alarm`() {
        val later = now.plus(8.days)
        assertEquals(emptyList(), ResetAlarmPlanner.plan(accounts, later, isEnabled = defaults))
    }

    @Test
    fun `alarm ids are stable per account and window`() {
        val first =
            ResetAlarmPlanner.plan(accounts, now, isEnabled = defaults).map { it.requestCode }
        val second =
            ResetAlarmPlanner.plan(accounts, now + 5.seconds, isEnabled = defaults).map {
                it.requestCode
            }
        assertEquals(first, second)
        assertEquals(first.size, first.toSet().size)
    }

    @Test
    fun `a window inside its grace seconds keeps its alarm`() {
        val resetsAt = now.plus(928.minutes)
        val alarms = ResetAlarmPlanner.plan(accounts, resetsAt + 5.seconds, isEnabled = defaults)
        assertEquals(true, alarms.any { it.accountId == "demo-grok" })
    }

    @Test
    fun `a window past its grace seconds gets no new alarm`() {
        val resetsAt = now.plus(928.minutes)
        val alarms = ResetAlarmPlanner.plan(accounts, resetsAt + 30.seconds, isEnabled = defaults)
        assertEquals(false, alarms.any { it.accountId == "demo-grok" })
    }

    @Test
    fun `external providers use the same alert policy without enum conversion`() {
        val providerId = ProviderId("community-provider")
        val reset = now + 2.days
        val window =
            QuotaWindow(
                id = "weekly",
                label = "Weekly",
                kind = WindowKind.Weekly,
                usedPercent = 62.0,
                resetsAt = reset,
                length = 7.days,
            )
        val external =
            ExternalAccountState(
                account = ExternalAccount("external-1", providerId, "person@example.test"),
                snapshot =
                    ExternalQuotaSnapshot(
                        providerId,
                        "external-1",
                        "Community",
                        listOf(window),
                        now,
                    ),
                lastError = null,
            )

        val alarms = ResetAlarmPlanner.planExternal(listOf(external), now) { _, _ -> true }

        assertEquals(1, alarms.size)
        assertEquals("external-1", alarms.single().accountId)
        assertEquals(reset + 10.seconds, alarms.single().triggerAt)
        assertEquals(62.0, alarms.single().usedBefore)
    }

    @Test
    fun `disabled or auth-expired external accounts do not schedule alerts`() {
        val providerId = ProviderId("community-provider")
        val window = QuotaWindow("weekly", "Weekly", WindowKind.Weekly, 20.0, now + 2.days, 7.days)
        val snapshot = ExternalQuotaSnapshot(providerId, "external-1", null, listOf(window), now)
        val disabled =
            ExternalAccountState(
                ExternalAccount("external-1", providerId, "account", isEnabled = false),
                snapshot,
                null,
            )
        val expired =
            ExternalAccountState(
                ExternalAccount("external-1", providerId, "account"),
                snapshot,
                QuotaErrorKind.Auth,
            )

        assertEquals(
            emptyList(),
            ResetAlarmPlanner.planExternal(listOf(disabled), now) { _, _ -> true },
        )
        assertEquals(
            emptyList(),
            ResetAlarmPlanner.planExternal(listOf(expired), now) { _, _ -> true },
        )
    }
}
