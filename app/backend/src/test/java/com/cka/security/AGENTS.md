# `com.cka.security`: tests

Tests for [`main/.../security`](../../../../../main/java/com/cka/security/AGENTS.md), all over real HTTP.

| Class | Covers |
|---|---|
| `EveryEndpointTest` | Reads the endpoints from the running application and calls each one anonymously |
| `AssistantKeyTest` | Missing, wrong and badly formed keys, other websites, and that the key is never logged |
| `IdentityProviderSignInTest` | The whole OpenID Connect flow, the role each endpoint needs, unverified addresses, forged requests |
| `SignInLimitsTest` | When a sign-in ends and what the page is told, with a clock the test moves |
| `StartTest` | Which configurations refuse to start, the local account, and sessions ending with a restart |

- **`FakeIdentityProvider` proves CKA's side only.** It cannot show which claims Google or Okta send.
- **An anonymous POST carries a valid forged-request token** in `EveryEndpointTest`. Without one Spring
  answers 403 before any role is checked, and the test would pass with the endpoint open.
