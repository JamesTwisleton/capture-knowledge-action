# `com.cka.security`: who may do what

Sign-in, roles, and the one list of endpoints anybody can reach (T26). Spring Security does the
work; this package configures it.

| Class | Does |
|---|---|
| `SecurityConfiguration` | The list of endpoints and the role each needs, how people sign in, and what refuses to start |
| `AssistantKeyConfiguration` | The key an assistant needs for `/mcp` (T18), and what refuses to start |
| `VerifiedEmailUserService` | Turns an identity provider's answer into a person named by their verified email address |
| `SignInLimits` | When a sign-in ends: 30 minutes without a person, or 12 hours |
| `AccessLists` | Which address has which role, from `cka.access.*` |
| `Role` | Viewer, approver, administrator. Each includes the ones before it |

## Adding an endpoint

**It is refused to everybody until you list it in `SecurityConfiguration`** with the lowest role that
should reach it: `VIEWER` reads what came of meetings; `APPROVER` accepts, rejects and retries; settings, and
anything nobody has decided yet, are `ADMINISTRATOR`. Forget, and an administrator gets a 403 too. Add it
to `IdentityProviderSignInTest`'s table and to `me.json` as well, or a test fails. `/api/me` tells the front end
from this list, so its button appears by itself. Name the path exactly: a pattern such as `/api/**` would open the
next endpoint without anybody deciding to.

## Asking who is signed in

Take a `java.security.Principal` parameter in the controller; `getName()` is the verified address, in
lower case, or `local` for the laptop account. Pass that to `AuditTrail`. Never take a name from the
request. The provider's display name is not used, because people can edit it.

## Gotchas

- **Do not call `authenticationEntryPoint(...)` or `failureHandler(...)`.** The first switches Spring's
  sign-in page off, the second its error message.
- **Roles are read at sign-in**, so a change needs a restart. Sessions are deliberately not kept across
  one, although DevTools would keep them.
- **Do not use `server.servlet.session.timeout`.** Tomcat counts every request, and an open page sends one every 3
  seconds. `SignInLimits` counts only requests with `X-Person-Active`, which the page adds when somebody touches it.
- **Another way to sign in must end in `startAt(...)`**, as the two here do. Without it every request fails with a 500.
- **There are two `SecurityFilterChain`s**, so the key opens only `/mcp` and signing in does not. Another is
  another list, which could open anything: `EveryEndpointTest` names both, and fails on a third.
- **`mcp-security` reads keys loosely.** Version 0.1.15 accepts a key with `.anything` after it
  ([issue 163](https://github.com/spring-ai-community/mcp-security/issues/163)) and crashes on one that ends in a dot.
  `AssistantKeyConfiguration` checks the key's shape first. Keep that when upgrading.
