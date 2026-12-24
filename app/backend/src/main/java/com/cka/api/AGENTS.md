# `com.cka.api` — the REST surface

What the front end calls. T15 owns this package and settles its conventions.
`UnstoredCapturesController` arrived early, with T09, because a meeting that was captured and never
stored needed a way back that a person chooses.

| Controller | Serves |
|---|---|
| `UnstoredCapturesController` | `GET /api/captures/unstored`, `POST /api/captures/unstored/retry` |
| `ActionsController` | `GET /api/actions`, `POST /api/actions/accept`, `POST /api/actions/reject`, `POST /api/actions/{id}/retry`, `POST /api/actions/{id}/dismiss` |
| `FailedStepsController` | `GET /api/failed-steps`, `POST /api/failed-steps/{id}/retry`, `…/switch`, `…/dismiss` |
| `UnmatchedMentionsController` | `POST /api/unmatched-mentions/{id}/link`, `POST /api/unmatched-mentions/{id}/dismiss` |
| `WorkItemsController` | `GET /api/work-items` |

The rest of the contract is agreed and not built. Its example JSON, and which part builds each endpoint,
is in [`src/test/resources/api`](../../../../../test/resources/api/AGENTS.md).

- **Controllers are thin.** They call a provider or a pipeline service and shape the response;
  the decision lives below them, where `PipelineWiringTest` and the provider tests reach it.
- **The name on a decision never comes from the request.** `DecidingPerson` is the one place
  that knows it: `CKA_USER_NAME` until T26's sign-in, then `Principal.getName()`.
- **A refusal gets its status in `RefusedDecisions`**, whichever controller it came through.
- **A `POST` that reads no body still demands JSON** (`consumes`). A form on another website can send
  anything else without asking the browser first.
- **Paths start `/api/`**, apart from Actuator's own `/actuator/`.
- **The browser calls this cross-origin** (port 3000 to 8080), so each controller carries
  `@CrossOrigin(origins = "${cka.api.allowed-origin}")`. Without it the response is opaque to
  `fetch()` even though `curl` sees it. Actuator's CORS is configured separately, in Compose.
- **Tested over a real port** with the JDK's HTTP client, as `HealthEndpointTest` is, which
  avoids the test-autoconfigure modules Spring Boot 4 rearranged.
