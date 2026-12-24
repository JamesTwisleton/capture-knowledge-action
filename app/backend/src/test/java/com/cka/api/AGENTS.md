# `com.cka.api` — REST tests

Tests for [`main/.../api`](../../../../../main/java/com/cka/api/AGENTS.md).

| Class | Covers |
|---|---|
| `UnstoredCapturesControllerTest` | listing and retrying unstored meetings over HTTP |
| `MeetingsControllerTest` | meetings, notes, chains, unmatched mentions and trust over HTTP; that no page ID or request reads a file outside the vault |
| `StatusControllerTest` | with the real timer: a hanging provider holds no request up and is asked once, and requests cost no paid check |
| `PromptsControllerTest` | listing and saving prompts, the shape of a refusal, and what another website may not do |
| `ActionsControllerTest` | listing, accepting and rejecting over HTTP, linking and dismissing a mention, whose name is recorded, what is refused, and the open tickets |
| `ScreensTest` | the front end's `tests-real/`, in real browsers, against this application with sign-in. Skipped unless `CKA_BROWSER_TESTS=true` |
| `CalibrationControllerTest` | the suggestions as the screen gets them, moving a line, whose name is recorded, and what is refused |

- **A real port and a database file of its own**, as `SqlCapturedItemsTest` has: what is being
  tested is the JSON a browser receives, which a call to the controller method would not show.
- **`prompts.json` and `prompt-request.json` in `resources/api/` are the contract**, for the front end's
  mock as well. The test sends one and compares the reply with the other.
- **Retry is tested here and not in `SqlCapturedItemsTest`.** These calls reach the real table,
  so one pair of tests proves the SQL and the status codes together.
