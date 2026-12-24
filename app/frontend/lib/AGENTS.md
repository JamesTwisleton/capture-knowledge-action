# `lib/` — talking to the back end

Pages ask through `api.ts` and never call `fetch` themselves, so what every call needs has one place to go.
**Sign-in (T26) needs changes here**, among them dropping the last answer when somebody is signed out. The
[walkthrough](../../../docs/delivery/walkthroughs/T16-A.md#merging-with-sign-in-pr-46) lists them.

- `usePolled(path)` asks every 3 seconds, and stops while the tab is hidden. Only the newest request counts. It keeps
  the last good answer when a request fails.
- `request(path, body)` sends a change, as a POST. What it throws has a message to show: the back end's own `detail`
  when there is one.
- A call that gets no answer in 10 seconds has failed. A change may still have been made, so refresh after a
  failure too.

`use-tickets.ts` gives the titles of open tickets. Never poll `/api/work-items`: each call reads every ticket from the
ticket system.

Types describe the [example JSON](../../backend/src/test/resources/api/AGENTS.md). Add a page's types here.
