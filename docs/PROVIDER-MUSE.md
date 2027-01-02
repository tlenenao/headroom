# Meta provider distinction: Muse vs Muse Code

**Status: consumer Muse is not implemented. Existing Headroom connector is Muse Code only.**

## Two separate products

| Product | Surface | Subscription/usage |
|---|---|---|
| Muse | Consumer personal AI agent in the Muse Android/iOS app and at muse.ai | Its own consumer usage allowance and subscription |
| Muse Code | Developer coding agent, terminal CLI, Meta Model API account | Separate developer subscription and CLI usage allowance |

Meta's consumer subscription help page describes Muse as its personal AI agent, says it is available in the mobile app and at muse.ai, and describes its own weekly usage allowance and paid plans:
- https://www.meta.com/help/subscriptions/1021145227643680/

Meta's Muse Code documentation explicitly calls Muse Code a terminal-based coding agent and says its subscription works only through the Muse Code CLI:
- https://dev.meta.ai/help/subscriptions/what-is-a-muse-code-subscription
- https://dev.meta.ai/docs/muse-code/subscriptions

## What the current connector actually does

The current implementation is unambiguously Muse Code:
- Authentication: device-code OAuth against `auth.meta.com`, matching the Muse Code CLI flow.
- Usage request: `POST https://api.meta.ai/muse-code/key`.
- User agent: `muse-code/1.0.2`.
- Quota payload: `subs_usage.window` and `subs_usage.weekly` returned by that endpoint.
- Existing fixtures and tests use plan labels such as `Muse Code Power Usage`.

Relevant code:
- `core/auth/src/commonMain/kotlin/dev/sebastiano/headroom/auth/MuseDeviceAuth.kt`
- `core/quota/src/commonMain/kotlin/dev/sebastiano/headroom/quota/MuseQuotaFetcher.kt`
- `core/quota/src/jvmTest/kotlin/dev/sebastiano/headroom/quota/MuseQuotaFetcherTest.kt`

Therefore this connector cannot be represented as support for the consumer Muse Android app. Its UI display name is changed to **Muse Code**. Its persisted provider id remains `muse` for compatibility with existing local accounts; do not reuse that id for consumer Muse.

## Consumer Muse implementation gate

Do not guess endpoints or reuse the Muse Code OAuth token. Consumer Muse must be treated as a separate provider with:
1. Authentication proven against the consumer app/site.
2. A read-only usage source proven to return consumer Muse usage/credits.
3. Fixture-based parsing tests with redacted sample payloads.
4. Clear VERIFIED / UNAVAILABLE states per metric.
5. Separate provider identity and account/session namespace from Muse Code.

Until those conditions are met, consumer Muse support must be shown as unavailable/not implemented, never as Muse Code quota data.


## Newer consumer Muse web research (2026-12)

A separate open-source implementation, Token Monitor PR #1305 (merged 2026-11-01), reports a working **muse.ai web** subscription reader using the signed-in site's settings action. It distinguishes Muse Web from Muse Code CLI and stores a manually supplied web Cookie separately. Its reported web response contains:
- `tier.name` / `tier.isPaid`
- `usage.percentUsed` and `usage.resetsAt` (epoch seconds)
- `topupBalance` and `topupTotal` (micro-dollar-like allowance units; not a weekly quota)
- A website display label for remaining tokens, which must not be reinterpreted as a measured token count or used to infer the weekly denominator.

References:
- https://github.com/Javis603/token-monitor/pull/1305
- https://github.com/Javis603/token-monitor/blob/main/src/shared/providers/muse/webLimits.js
- https://github.com/Javis603/token-monitor/blob/main/tests/fixtures/museWeb.js

This is promising evidence for the **consumer web service**, but it is not yet a verified Android-native integration. The PR explicitly says live signed-in acceptance remains unverified, and its captured fixture was a Free account. It uses manually supplied muse.ai web Cookies, not Muse Code credentials. A native Android implementation should first try a dedicated WebView sign-in to muse.ai, keep its cookie jar isolated per account, encrypt the resulting session at rest, and call the consumer web subscription action read-only. Do not copy the Cookie into logs or settings exports. Confirm the same account and subscription data in the Android app before declaring this connector VERIFIED.

## Muse Code endpoint reliability warning

The current Headroom Muse Code quota fetcher uses the older `POST /muse-code/key` response's `subs_usage` object. An open issue in Meta's Muse Code SDK reports that `subs_usage` disappeared from that endpoint on 2026-09-11 and that the CLI's usage event stream was not then pollable:
- https://github.com/meta-models/muse-code-sdk/issues/9

Consequently the existing fixture-based tests prove parsing of the old payload, not that the live Muse Code endpoint still supplies quota windows. Until revalidated against the current CLI or a documented replacement, Muse Code quota should also be treated as potentially UNAVAILABLE rather than assumed operational.
