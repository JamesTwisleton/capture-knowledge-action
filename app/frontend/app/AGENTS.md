# `app/` — App Router pages

Next.js App Router. `layout.tsx` is the shell every page renders inside: the name, `nav.tsx`,
`connection.tsx` and `sign-in.tsx`. `page.tsx` is the status page, with its parts in `providers.tsx`,
`stuck-meetings.tsx`, `failed-steps.tsx` and `demo-reset.tsx`, which is there only in demo mode. Each other page gets a
directory: `triage/`, `prompts/`, and `meetings/[chainId]/` for one meeting's note and history.

See the parent [`frontend/AGENTS.md`](../AGENTS.md) for the frontend-wide conventions (hand-picked
dependencies, `NEXT_PUBLIC_API_URL`, polling-based file watching, the dev Dockerfile).

## Adding a page

1. Make `app/<name>/page.tsx`, and add its line to `PAGES` in `nav.tsx`, with `needs` if not everybody may read it.
2. Read data with `usePolled` and show it inside `<Section>`, which handles loading and failure.
3. Send a change with `request(path, body)`, then call `refresh()`.
4. Its styles are probably in `globals.css` already, under a heading that names the page.
5. Add the endpoints it calls to `mock/server.mjs`, and its tests to `tests/`.
6. Give it its own `<title>`. `tests/accessibility.spec.ts` finds the page by its folder and fails without one.

## Conventions

- **Never put raw HTML on a page**, for example with `dangerouslySetInnerHTML`. Titles, passages and
  provider messages are other people's words, and React shows them as text. A test looks for it.
- **Make a link from data only if it starts with `https://`.** `javascript:` runs code.
- **Show a note only with `NoteText`**, which has [its own rules](meetings/[chainId]/AGENTS.md).
- **Times come from the back end and ages from this device's clock**, so a wrong clock shows wrong ages.
- **The browser calls the backend, so the URL is a host address.** Always `NEXT_PUBLIC_API_URL`,
  never a Docker service name — nothing resolves `backend` outside the Compose network. This is
  T04's recorded decision: the browser hits the exposed host port directly rather than the Next
  server proxying it.
- **Treat a failed fetch as "cannot connect", not "fine".** A backend that is up but whose CORS
  headers block the read is indistinguishable from a stopped one *from this code's position*, and
  claiming otherwise is exactly the bug #24 had to fix. Report what you can actually observe.

## Buttons that change something

- **Say what it costs and sends before it is pressed.** [`Answers`](../components/AGENTS.md) makes you.
- **Nothing may slide under a finger.** `aim.tsx` wraps every page, and ignores a press where another button was half
  a second ago. In a test the clock is stopped, so let 600 ms pass before pressing a button that has just come back.

## For a keyboard, a screen reader and a finger

- **Before the focused button goes, or is off, move the focus**, usually to the `role="status"` that will say what
  happened. Use `preventScroll`, or the page moves under a finger. While something is sent, use `aria-disabled`.
- **A name must make sense alone and begin with the words on the button**: "Reject: close 142, from Payments".
- **Put news in an element that was there already.** `Section` does it for "cannot connect", and with `arrives` for what
  comes by itself.
- **On touch, 44 by 44 points** for all but links inside a sentence. The test measures it.

## Who may do what

- **Show a button only to somebody who may use it.** Ask `useMay()` about the request that it sends, and never look at
  the role: who may do what is the back end's list, and `/api/me` repeats it. The back
  end refuses the rest whatever the page shows, so this is a kindness and not the protection.
- Signing in happens on the back end's own page, so no password passes through here. `sign-in.tsx` shows who is signed
  in. `t26_sign_in.test.sh` reads its `data-signed-in-as` attribute, and presses the first link or button inside it.

## Two couplings that are easy to break by accident

Both are asserted by checks in [`app/scripts/tests/`](../../scripts/tests/), so breaking either
fails CI — but the failure reads oddly if you don't know the coupling is there.

1. **The words `What CKA is connected to` in `page.tsx`.** `t03_hot_reload_frontend.test.sh` proves hot
   reload by `sed`-ing that exact phrase out of this file and waiting for its replacement to be served.
   Reword that sentence and the check fails with "edit never appeared", pointing at `WATCHPACK_POLLING`
   rather than at the rename that actually caused it.
2. **The `data-connection-state` attribute in `connection.tsx`**, whose value is one of `checking`,
   `connected`, `disconnected`, with an inline `color` beside it. `t04_connectivity.test.sh` renders the
   page in headless Chrome and asserts that both change when the backend container stops and starts. It
   does *not* assert the colour values, so choosing others is free, but moving them to a class is not.
