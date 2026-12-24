# `tests-real/` — browser tests against the real back end

`ScreensTest` in [`app/backend`](../../backend/src/test/java/com/cka/api/AGENTS.md) starts CKA with a made-up identity
provider and ticket system, runs these, and then checks what was posted and under whose name:

    CKA_BROWSER_TESTS=true ./mvnw test -Dtest=ScreensTest      # from app/backend, on ports 3200 and 8280

- **Add only what the [mock](../mock/AGENTS.md) cannot show.** These are slower and share one database, so each browser
  accepts a ticket of its own.
- They do not run with `npm test`, nor with a plain `mvn test`.
