# `com.cka.api` — the REST surface

What the front end calls. T15 owns this package and settles its conventions; the one controller
here arrived early, with T09, because a meeting that was captured and never stored needed a way
back that a person chooses.

| Controller | Serves |
|---|---|
| `MeController` | `GET /api/me`: who is signed in, their role, and the token to send with changes |
| `UnstoredCapturesController` | `GET /api/captures/unstored`, `POST /api/captures/unstored/retry` |

- **Controllers are thin.** They call a provider or a pipeline service and shape the response;
  the decision lives below them, where `PipelineWiringTest` and the provider tests reach it.
- **Paths start `/api/`**, apart from Actuator's own `/actuator/`.
- **A new endpoint is refused until it is listed** in
  [`SecurityConfiguration`](../security/AGENTS.md) with the role it needs.
- **Whose name goes on a decision** is `Principal.getName()`, never anything in the request.
- **The browser calls this cross-origin** (port 3000 to 8080). `SecurityConfiguration` allows the
  front end's origin for every endpoint, Actuator's included, so a controller needs no `@CrossOrigin`.
  A method other than GET or POST has to be added there.
- **Tested over a real port** with the JDK's HTTP client, as `HealthEndpointTest` is, which
  avoids the test-autoconfigure modules Spring Boot 4 rearranged.
