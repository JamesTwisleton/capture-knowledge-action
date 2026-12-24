# `app/triage/` — the triage page

What waits for a person, what failed, how often people agreed to a close, and what became of the rest.

- **`waiting.tsx` keeps every card in its place** until somebody leaves the page, answered or not, and adds new
  ones underneath. Lists elsewhere may move; one with buttons that change tickets may not. So on these
  cards a title and an outcome have two lines each, always, and a problem is shown over the page, not in it.
  That message takes the taps on it, and for a second after it goes, because there may be a button underneath.
  "Cannot connect" has a place kept for it beside "Accept 9 comments".
- **A viewer gets the same cards with no buttons.** An answer refused because of who gave it was not carried out, and
  after any other failure nobody knows yet, so only those say "if it was carried out after all".
- **"Accept 9 comments" never includes a close**, and sends only the numbers that are on the screen. The back end
  refuses a mixture as well.
- **What the back end last said decides what a card shows.** A failed request proves nothing, because the answer
  may have been carried out, so the page asks again after one.
- **Ask for a ticket's title through [`lib/use-tickets.ts`](../../lib/AGENTS.md).** Each call to `/api/work-items` reads
  every ticket from the ticket system.
- **Failed cards keep their place too** (`failed.tsx`), with the buttons from [`Answers`](../../components/AGENTS.md).
- **Unmatched mentions** (`unmatched.tsx`) read the tickets once, when somebody first wants to choose one, and keep them until the
  page is left.
- **Suggestions** (`suggestions.tsx`) send `from` and `to` back exactly as they came, and always show `caution`.
- **The lines** (`lines.tsx`) can be moved by hand only after the back end has said what that would have changed. The line for
  closes is not here, and the back end refuses to move it.
