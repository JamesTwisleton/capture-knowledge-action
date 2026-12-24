# `app/triage/` — the triage page

What waits for a person, what failed, how often people agreed to a close, and what became of the rest.

- **`waiting.tsx` keeps every card in its place** until somebody leaves the page, answered or not, and adds new
  ones underneath. Lists elsewhere may move; one with buttons that change tickets may not. For the same reason
  a ticket's title has its line before it arrives.
- **"Accept 9 comments" never includes a close**, and sends only the numbers that are on the screen. The back end
  refuses a mixture as well.
- **What the back end last said decides what a card shows.** A failed request proves nothing, because the answer
  may have been carried out, so the page asks again after one.
- **Ask for `/api/work-items` through `use-tickets.ts`.** Each call reads every ticket from the ticket system.
- The failed cards have no buttons yet: Retry and Dismiss are in PR 71's back end, and go in `ProposalCard`'s
  `children`. Suggestions and unmatched mentions are part E of T16.
