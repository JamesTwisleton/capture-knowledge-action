# `lib/` — talking to the back end

`api.ts` is the only file that calls `fetch`, so what every call needs has one place to go. **Sign-in (T26)
needs two things here**: `credentials: 'include'` on every call, and the `X-CSRF-TOKEN` header on a change.

- `usePolled(path)` asks every 3 seconds, and stops while the tab is hidden. Only the newest request counts. It keeps
  the last good answer when a request fails.
- `request(path, body)` sends a change. What it throws has a message to show: the back end's own `detail`
  when there is one.
- A call that gets no answer in 10 seconds has failed. A change may still have been made, so refresh after a
  failure too.

Types describe the [example JSON](../../backend/src/test/resources/api/AGENTS.md). Add a page's types here.
