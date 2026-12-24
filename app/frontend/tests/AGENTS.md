# `tests/` — browser tests

Playwright, against the built front end and the [mock](../mock/AGENTS.md), on ports 3100 and 8180. They run in
Chrome and in WebKit, Safari's engine, at iPad and iPhone sizes.

- **Install the clock** (`page.clock.install`) at a moment that suits the example JSON. The page's
  timers then wait for `page.clock.runFor`, and "10 minutes ago" stays true.
- **Answer with `page.route`** for a state the example JSON does not have.
- Find things as a person would, by role and name, not by class.

They prove nothing about the real back end. That it can be read from a browser is `t04_connectivity.test.sh`.
