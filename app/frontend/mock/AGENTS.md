# `mock/` — a stand-in back end

`npm run mock` serves the [example JSON](../../backend/src/test/resources/api/AGENTS.md) that the back end's
own tests compare with, so the two sides cannot drift apart. No dependency, and it keeps nothing. To see
another state, answer the request in the test with `page.route`. Everybody is signed in as an administrator, and
nothing is refused.

It answers only the front end at `http://localhost:3100`. Set `FRONT_END` for another.
