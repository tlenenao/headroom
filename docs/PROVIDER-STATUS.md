# Suivi des connecteurs grand public

Dernière mise à jour : 2026-12-31. Aucune validation n'a été faite avec un compte réel pendant ce travail.
Les nombres de tests sont les `@Test` du fichier de tests de quota ; leur résultat vient de la CI.

| Fournisseur / produit | Authentification | Source des quotas | Données | Multi-comptes | Tests | Validation réelle | Fiabilité | État | Commit | Problèmes |
|---|---|---|---|---|---|---|---|---|---|---|
| ChatGPT (limites Codex de l'abonnement) | OAuth | `chatgpt.com/backend-api/wham/usage` | Fenêtres Codex | Oui | 9 | Fixture | Endpoint interne | Implémenté (partiel) | antérieur | Les limites de messages du chat ne sont pas lues |
| Claude | OAuth | `api.anthropic.com` (usage OAuth) | Fenêtres 5 h et hebdomadaires | Oui | 21 | Fixture | Endpoint interne | Implémenté | antérieur | À confronter à claude.ai avec un compte réel |
| Grok (Grok Build / CLI) | OAuth | `cli-chat-proxy.grok.com` | Crédits et fenêtres | Oui | 26 | Fixture | Endpoint interne | Implémenté (partiel) | antérieur | Limites du chat grok.com à étudier |
| Meta Muse (muse.ai) | Cookie web | Server action `fetchSubscriptionAction` | Offre, % hebdo, réinitialisation, solde | Non (pas encore intégré) | 7 | Fixture | Fragile : interface web interne | En cours | voir git log | Pas de `Provider`, pas de connexion WebView, pas d'UI |
| Muse Code (hors périmètre grand public) | Device code | `api.meta.ai/muse-code/key` | Fenêtres | Oui | 8 | Fixture | Voir PROVIDER-MUSE.md | Implémenté | antérieur | `subs_usage` signalé absent |
| Gemini | | | | | | Non testée | | À étudier | | |
| Mistral Le Chat | | | | | | Non testée | | À étudier | | |
| Kimi (grand public) | | | | | | Non testée | | À étudier | | Le connecteur `kimi` existant est Kimi Code |
| Perplexity | | | | | | Non testée | | À étudier | | |
| Manus | | | | | | Non testée | | À étudier | | |
| DeepSeek | | | | | | Non testée | | À étudier | | |
| Google Antigravity | | | | | | Non testée | | À étudier | | |
