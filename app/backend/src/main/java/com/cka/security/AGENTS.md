# `com.cka.security`: who may do what

Sign-in, roles, and the one list of endpoints anybody can reach (T26). Spring Security does the
work; this package configures it.

| Class | Does |
|---|---|
| `SecurityConfiguration` | The list of endpoints and the role each needs, how people sign in, and what refuses to start |
| `VerifiedEmailUserService` | Turns an identity provider's answer into a person named by their verified email address |
| `AccessLists` | Which address has which role, from `cka.access.*` |
| `Role` | Viewer, approver, administrator. Each includes the ones before it |

## Adding an endpoint

**It is refused to everybody until you list it in `SecurityConfiguration`** with the lowest role that
should reach it: `VIEWER` reads what came of meetings; `APPROVER` accepts, rejects and retries; settings, and
anything nobody has decided yet, are `ADMINISTRATOR`. Forget, and an administrator gets a 403 too. Add it
to `IdentityProviderSignInTest`'s table as well, which fails until you do. Name the path exactly: a pattern such as `/api/**` would open the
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
- **A second `SecurityFilterChain`** (T18 may bring one) is a second list, which could open anything.
  `EveryEndpointTest` fails when there is one, so adding it is a deliberate change to that test.
