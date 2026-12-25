# `lib/` — talking to the back end

Pages ask through `api.ts` and never call `fetch` themselves, so what every call needs has one place to go.

- `usePolled(path)` asks every 3 seconds, and stops while the tab is hidden. Only the newest request counts. It keeps
  the last good answer when a request fails.
- Every call sends the session's cookie, and a change sends the session's token too (T26). It is not sent if
  somebody else has signed in since the page last asked, because it would carry their name. When
  somebody else is here, or nobody, `ForOnePerson` in `app/sign-in.tsx` starts the page again, so that nothing the last
  person was reading stays.
- **The back end signs out somebody who does nothing for 30 minutes**, and pages ask by themselves, so a call says
  `X-Person-Active` when somebody has touched the page since the last one. `useEnded()` is why somebody was signed out.
- `useMe()` is who is signed in, learnt from `/api/me` before the first answer is given to a page. `useMay()` says
  whether the back end would let them make a request, such as `POST /api/actions/{id}/retry`.
- `request(path, body)` sends a change, as a POST unless told otherwise. What it throws has a message to show: the back end's own `detail`
  when there is one.
- A call that gets no answer in 10 seconds has failed. A change may still have been made, so refresh after a
  failure too.

`use-tickets.ts` gives the titles of open tickets. Never poll `/api/work-items`: each call reads every ticket from the
ticket system.

`use-kept.ts` keeps each thing of a polled list in its place until somebody leaves the page.

Types describe the [example JSON](../../backend/src/test/resources/api/AGENTS.md). Add a page's types here.
