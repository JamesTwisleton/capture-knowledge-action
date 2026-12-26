# `tests/` — browser tests

Playwright, against the built front end and the [mock](../mock/AGENTS.md), on ports 3100 and 8180. They run in
Chrome and in WebKit, Safari's engine, at iPad and iPhone sizes.

- **Stop the clock** (`page.clock.pauseAt`) at a moment that suits the example JSON, or "10 minutes ago"
  changes from day to day. `install` alone lets it run on, and then a test of timing passes by waiting.
- **Answer with `page.route`** for a state the example JSON does not have.
- **Open a page with `open`** from `people.ts` if the test presses something. The clock is stopped, and a press just after the
  page has moved is ignored.
- **Sign in as somebody with less access** with `signedInAs` from `people.ts`.
- **`accessibility.spec.ts` opens every page in every state** and runs axe on it. A page with a new `[part]` in its address needs
  an example in `PARTS`, and a new way for a page to be needs a line in `STATES`.
- Find things as a person would, by role and name, not by class.

They prove nothing about the real back end. [`tests-real/`](../tests-real/AGENTS.md) does, for signing in, accepting and being
refused.
