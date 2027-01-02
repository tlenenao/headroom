# Suivi des connecteurs grand public

Dernière mise à jour : 2027-01-02. Aucune validation n'a été faite avec un compte réel pendant ce travail.
Les nombres de tests sont les `@Test` du fichier de tests de quota ; leur résultat vient de la CI.

| Fournisseur / produit | Authentification | Source des quotas | Données | Multi-comptes | Tests | Validation réelle | Fiabilité | État | Commit | Problèmes |
|---|---|---|---|---|---|---|---|---|---|---|
| ChatGPT (limites Codex de l'abonnement) | OAuth | `chatgpt.com/backend-api/wham/usage` | Fenêtres Codex | Oui | 9 | Fixture | Endpoint interne | Implémenté (partiel) | antérieur | Les limites de messages du chat ne sont pas lues |
| Claude | OAuth | `api.anthropic.com` (usage OAuth) | Fenêtres 5 h et hebdomadaires | Oui | 21 | Fixture | Endpoint interne | Implémenté | antérieur | À confronter à claude.ai avec un compte réel |
| Grok (Grok Build / CLI) | OAuth | `cli-chat-proxy.grok.com` | Crédits et fenêtres | Oui | 26 | Fixture | Endpoint interne | Implémenté (partiel) | antérieur | Limites du chat grok.com à étudier |
| Meta Muse (muse.ai, consumer) | WebView isolée / cookie manuel | Server action `fetchSubscriptionAction` découverte dans les scripts Next.js | Offre, % hebdo, réinitialisation, solde top-up | Oui (profil WebView par compte) | 7 | Fixtures | Fragile : interface web interne | Intégré Android, validation réelle restante | antérieur | Action ID et payload peuvent changer ; aucun compte réel validé |
| Muse Code (hors périmètre grand public) | Device code | `api.meta.ai/muse-code/key` | Fenêtres | Oui | 8 | Fixture | Voir PROVIDER-MUSE.md | Implémenté | antérieur | `subs_usage` signalé absent |
| Gemini | | | | | | Non testée | | À étudier | | Aucune source fiable trouvée pour les compteurs de l’application |
| Mistral Vibe (Vibe Code) | OAuth/jeton Mistral (à raccorder) | `/v1/billing/subscription` et `/v1/billing/budget` du client officiel | Budget mensuel Vibe + fenêtre hebdo si fournie | Runtime externe prévu, authentification non intégrée | 5 | Fixtures ajoutées, non exécutées ici | Endpoints et schéma présents dans le client officiel Mistral Vibe ; budget peut répondre 403 selon permissions | Lecteur implémenté, auth/runtime à raccorder | en cours | Ne mesure pas le chat Le Chat ni le budget API Studio ; `/budget` peut exiger `see_org_inference_usage` |
| Kimi Membership / Kimi Code (pool mensuel partagé) | OAuth Kimi Code | `api.kimi.com/coding/v1/usages` | Pool mensuel membership, fenêtre 5 h Code si renvoyée, bonus quota | Oui (compte Kimi Code) | tests Kimi existants | Fixtures | Endpoint coding officiel ; pool mensuel partagé documenté par Kimi | Partiel : mesure le pool membership via Code, pas l'app web seule | en cours | Go n'inclut pas Kimi Code ; auth consumer web séparée absente |
| Perplexity (chat Pro/Max) | Session navigateur (à intégrer) | `perplexity.ai/rest/rate-limit/all` | Recherches restantes, sans total publié | | | Non testée | Endpoint interne, protection anti-robots | À étudier | | Pas de total : pas de pourcentage |
| Perplexity Computer (usage Computer, pas le chat Pro/Max) | OAuth 2.1 PKCE, scope `asi:query` (à intégrer) | MCP officiel `https://www.perplexity.ai/rest/computer/mcp`, outil `usage_get` | Inclus, crédits, siège et pool partagé | Non (auth DCR/PKCE à intégrer) | 5 | Fixtures ajoutées, non exécutées ici | MCP officiel, schéma documenté | Lecteur implémenté, runtime non activé | `b5f8b8e` | Ne mesure pas les quotas du chat Perplexity Pro/Max |
| Manus | Clé API | `api.manus.ai/v2/usage.availableCredits` | Solde de crédits, quota mensuel, crédits renouvelables | Oui | 6 | Fixtures | API officielle documentée | Implémenté | en cours | Aucun compte réel validé ; logo provisoire |
| DeepSeek (API prépayée, pas le chat) | Clé API | `api.deepseek.com/user/balance` | Solde, sans fenêtre | Oui | 5 | Fixtures | API officielle documentée | Implémenté | en cours | Absent des widgets (aucune jauge) ; aucun compte réel validé |
| Google Antigravity | OAuth Google (non intégré) | Endpoints internes `v1internal:retrieveUserQuota*` | Fenêtres 5 h et hebdomadaires | | | Non testée | Endpoints internes | À étudier | | Des sources secondaires signalent des comptes suspendus pour usage de cette connexion par un outil tiers |


## Sources et frontières produit

- **Meta Muse consumer** : l'intégration Android existe désormais dans le catalogue enum, le parcours WebView isolé par compte, le stockage de cookie et le lecteur de quotas. Elle reste fragile parce qu'elle dépend d'une Server Action interne Next.js ; l'absence de validation sur un compte réel empêche de la qualifier de vérifiée.
- **Perplexity Computer** : la documentation officielle décrit le serveur MCP, son OAuth 2.1 PKCE avec scope `asi:query`, son endpoint Streamable HTTP et l'outil read-only `usage_get`. Le lecteur Headroom consomme uniquement cet outil et sépare l'allocation incluse, les crédits, le quota de siège et le pool partagé. Il ne prétend pas mesurer les limites de chat Pro/Max. L'authentification DCR/PKCE et l'enregistrement du runtime restent à implémenter.
- **Mistral Vibe** : la documentation officielle confirme des enveloppes Vibe mensuelles et, selon l'offre, hebdomadaires, mais la lecture utilisateur documentée passe par `/usage` dans Vibe. L'Admin API de métriques est réservée à Enterprise. Aucun endpoint personnel public et stable de lecture de quota n'est actuellement retenu ; pas de connecteur factice.
- **Kimi Membership** : les crédits mensuels sont partagés entre les fonctions de l'abonnement, dont Kimi Code et l'app web. Le lecteur existant `/coding/v1/usages` sait déjà lire `monthly_quota` et les fenêtres Code ; il expose maintenant aussi les montants `used_credits / monthly_limit` lorsqu'ils sont fournis. Cela mesure le pool partagé pour les comptes ayant accès à Kimi Code, mais ne constitue pas encore une authentification autonome de l'app Kimi grand public (notamment les offres sans Kimi Code). L'Open Platform API reste un produit distinct.
- **Gemini app** : Google documente des limites basées sur la complexité, avec une actualisation de cinq heures et une limite hebdomadaire, mais aucune API publique de lecture des compteurs personnels n'est retenue à ce stade.

Liens de référence :
- Perplexity Computer MCP : https://www.perplexity.ai/rest/computer/mcp (documentation : https://perplexity.mintlify.app/docs/getting-started/integrations/computer-mcp-server)
- Mistral Vibe : https://github.com/mistralai/mistral-vibe/blob/main/vibe/app_server/_billing.py et https://github.com/mistralai/mistral-vibe/blob/main/vibe/cli-rust/src/usage_app.rs
- Kimi Membership / Kimi Code : https://www.kimi.com/en/help/membership/membership-overview et https://www.kimi.com/en/help/kimi-code/benefits
- Gemini : https://gemini.google/gp/subscriptions/
- DeepSeek : https://api-docs.deepseek.com/api/get-user-balance
- Manus : https://open.manus.ai/docs/v2/usage.availableCredits
