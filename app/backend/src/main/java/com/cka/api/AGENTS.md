# `com.cka.api` — the REST surface

What the front end calls. T15 owns this package and settles its conventions; the one controller
here arrived early, with T09, because a meeting that was captured and never stored needed a way
back that a person chooses.

| Controller | Serves |
|---|---|
| `UnstoredCapturesController` | `GET /api/captures/unstored`, `POST /api/captures/unstored/retry` |
| `PromptsController` | `GET /api/prompts`, `POST /api/prompts` |

- **Controllers are thin.** They call a provider or a pipeline service and shape the response;
  the decision lives below them, where `PipelineWiringTest` and the provider tests reach it.
- **Paths start `/api/`**, apart from Actuator's own `/actuator/`.
- **The browser calls this cross-origin** (port 3000 to 8080), so each controller carries
  `@CrossOrigin(origins = "${cka.api.allowed-origin}")`. Without it the response is opaque to
  `fetch()` even though `curl` sees it. Actuator's CORS is configured separately, in Compose.
- **Changes are sent as JSON, in a `@RequestBody`.** A form on another website can post here without
  asking the browser first, but it cannot send JSON, so Spring answers it with a 415. Never bind a
  change to form fields or query parameters.
- **A refusal is `application/problem+json`**, with `status` and `detail`. Throw
  `ResponseStatusException` with a reason a person can read; `application.yaml` turns on the rest. An
  unexpected failure (500) is still Boot's own error JSON, without a `detail`.
- **Tested over a real port** with the JDK's HTTP client, as `HealthEndpointTest` is, which
  avoids the test-autoconfigure modules Spring Boot 4 rearranged.
