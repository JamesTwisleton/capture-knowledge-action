# Frontend (`app/frontend/`)

The CKA web UI: Next.js 16, React 19, TypeScript 7, on Node 24 (current LTS as of 2026-09-25 —
check before assuming it still is).

| | |
|---|---|
| Run the stack | `docker compose up -d` from `app/` |
| Apply a code change | Just save — the dev server polls the mounted source and rebuilds |
| Dependencies | `npm ci` against the committed lockfile; never `npm install` in the image |
| Work without a backend | `npm run mock`, and beside it `NEXT_PUBLIC_API_URL=http://localhost:8180 npx next dev -p 3100` |
| Browser tests | `npx playwright install chromium webkit` once, then `npm test`. It uses the same two ports, so stop those first |
| Debugger | Always listening on 9229 — just attach, or open `chrome://inspect` |

## Conventions

- **Dependencies are hand-picked and few.** Four runtime (`next`, `react`, `react-dom`, and
  `react-markdown` for notes) and six for types, building and tests, of which
  `@axe-core/playwright` finds what somebody with a screen reader or a keyboard cannot use. Adding one needs a reason a reviewer
  would accept, and [a step on every running copy](../../docs/docker-environment.md#a-new-front-end-package).
- **The browser, not the container, calls the backend.** Use `NEXT_PUBLIC_API_URL`, which points
  at a host port — Docker service names don't resolve outside the network.
- **Polling, not filesystem events.** `WATCHPACK_POLLING=true` is set in compose because native
  watch events don't cross a bind mount reliably. Remove it and hot reload breaks silently.
- **`tsconfig.json` is effectively Next's.** It rewrites the file on build to add what it needs
  (`jsx: react-jsx`, `allowJs`, `resolveJsonModule`), so match its output rather than fighting it.
- **Check before you build** — read the existing source before implementing a ticket; an earlier
  one may already have covered part of it.
- Every acceptance criterion gets a test that runs in CI.
- **Every call goes through `lib/api.ts`**, which sends the session's cookie, and with a change its token (T26). It
  asks `/api/me` just before each change, because one sent after the session has ended gets a 403, not a 401.

## Layout

- `app/` — App Router pages, with [their own `AGENTS.md`](app/AGENTS.md). Two acceptance checks depend
  on specifics of the markup, so read its "two couplings" section before editing.
- [`components/`](components/AGENTS.md) — parts that more than one page uses.
- [`lib/api.ts`](lib/AGENTS.md) — the only file that calls the back end.
- [`mock/`](mock/AGENTS.md) — a stand-in back end, serving the example JSON.
- [`tests/`](tests/AGENTS.md) — browser tests against the mock: `npm test`.
- `Dockerfile` — dev image running `next dev` as the base image's `node` user (UID 1000).
  `node_modules` and `.next` are named volumes so host copies never shadow the container's.
  Alpine, deliberately: for Node it scans far cleaner than the Debian variants.
- `Dockerfile.production` — what an organisation runs: the output of `next build`, no source. Its
  `NEXT_PUBLIC_API_URL` is empty, and fixed when the image is built, because Caddy serves the
  backend from the same address. So write `${API_URL}/api/…`, and never assume `API_URL` has a host.

<!-- BEGIN:nextjs-agent-rules -->

## This is NOT the Next.js you know

This version has breaking changes — APIs, conventions, and file structure may all differ from your training data. Read the relevant guide in `node_modules/next/dist/docs/` (resolved from this file's directory; in monorepos the `next` package may not be visible from the repo root) before writing any code. Heed deprecation notices.

This block is written and re-added by `next dev` — verify at `node_modules/next/dist/server/lib/generate-agent-files.js`. Removing it from a diff only re-creates the uncommitted change; committing it with your work keeps the tree clean.

<!-- END:nextjs-agent-rules -->
