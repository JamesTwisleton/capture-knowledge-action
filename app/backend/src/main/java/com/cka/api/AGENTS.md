# `com.cka.api` — the REST surface

What the front end calls. T15 owns this package and settles its conventions.
`UnstoredCapturesController` arrived early, with T09, because a meeting that was captured and never
stored needed a way back that a person chooses.

| Controller | Serves |
|---|---|
| `MeController` | `GET /api/me`: who is signed in, their role, the requests they would not be refused, and the token to send with changes |
| `UnstoredCapturesController` | `GET /api/captures/unstored`, `POST /api/captures/unstored/retry` |
| `PromptsController` | `GET /api/prompts`, `POST /api/prompts` |
| `MeetingsController` | `GET /api/meetings`, `/api/meetings/{chainId}/note`, `/api/meetings/{chainId}/chain`, `/api/unmatched-mentions`, `/api/trust` |
| `StatusController` | `GET /api/status`, from what [`ProviderChecks`](../provider/AGENTS.md) last found. Never call `checkHealth` from a request |
| `ActionsController` | `GET /api/actions`, `POST /api/actions/accept`, `POST /api/actions/reject`, `POST /api/actions/{id}/retry`, `POST /api/actions/{id}/dismiss` |
| `FailedStepsController` | `GET /api/failed-steps`, `POST /api/failed-steps/{id}/retry`, `…/switch`, `…/dismiss` |
| `UnmatchedMentionsController` | `POST /api/unmatched-mentions/{id}/link`, `POST /api/unmatched-mentions/{id}/dismiss` |
| `CalibrationController` | `GET /api/suggestions`, `GET /api/thresholds`, `PUT /api/thresholds` |
| `WorkItemsController` | `GET /api/work-items` |
| `DemoController` | `POST /api/demo/reset` (T19). 404 unless CKA is in demo mode |

Each reply's example JSON is in [`src/test/resources/api`](../../../../../test/resources/api/AGENTS.md).
The paths are in [T15's brief](../../../../../../../../docs/delivery/briefs/T15.md).

- **Controllers are thin.** They call a provider or a pipeline service and shape the response;
  the decision lives below them, where `PipelineWiringTest` and the provider tests reach it.
- **The name on a decision never comes from the request.** Take a `Principal` and use `getName()`.
- **A refusal gets its status in `RefusedDecisions`**, whichever controller it came through.
- **A `POST` that reads no body still demands JSON** (`consumes`). A form on another website can send
  anything else without asking the browser first.
- **Paths start `/api/`**, apart from Actuator's own `/actuator/`.
- **A new endpoint is refused until it is listed** in
  [`SecurityConfiguration`](../security/AGENTS.md) with the role it needs.
- **The browser calls this cross-origin** (port 3000 to 8080). `SecurityConfiguration` allows the
  front end's origin for every endpoint, Actuator's included, so a controller needs no `@CrossOrigin`.
  A method other than GET, POST or PUT has to be added there.
- **A request names a meeting by its chain ID, never by a path.** `KnowledgeProvider.read` checks where
  the note really is as well.
- **Changes are sent as JSON, in a `@RequestBody`.** A form on another website can post here without
  asking the browser first, but it cannot send JSON, so Spring answers it with a 415. Never bind a
  change to form fields or query parameters.
- **Refuse with `application/problem+json`**, carrying `status` and `detail`. Throw
  `ResponseStatusException` with a reason a person can read; `application.yaml` turns on the rest. A
  500 is still Boot's own error JSON, a CORS 403 is plain text, a 401 is empty, and a 403 for want of a role is
  Boot's JSON: none has a `detail`.
- **Tested over a real port** with the JDK's HTTP client, as `HealthEndpointTest` is, which
  avoids the test-autoconfigure modules Spring Boot 4 rearranged.
- **`DeletedMeetingsController` takes a title and not a chain ID**, the one exception to the rule above: a
  meeting captured twice has two chains, and both have to go. The title never reaches a path.
