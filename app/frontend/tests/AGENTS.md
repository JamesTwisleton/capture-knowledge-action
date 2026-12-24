# `tests/` — browser tests

Playwright, against the built front end and the [mock](../mock/AGENTS.md), on ports 3100 and 8180. They run in
Chrome and in WebKit, Safari's engine, at iPad and iPhone sizes.

- **Stop the clock** (`page.clock.pauseAt`) at a moment that suits the example JSON, or "10 minutes ago"
  changes from day to day. `install` alone lets it run on, and then a test of timing passes by waiting.
- **Answer with `page.route`** for a state the example JSON does not have.
- Find things as a person would, by role and name, not by class.

They prove nothing about the real back end. [`tests-real/`](../tests-real/) does, for signing in, accepting and being
refused. `ScreensTest` in the back end starts CKA with a made-up identity provider and ticket system, and runs them:

    CKA_BROWSER_TESTS=true ./mvnw test -Dtest=ScreensTest      # from app/backend, on ports 3200 and 8280

Add to them only what the mock cannot show: they are slower, and share one database.
