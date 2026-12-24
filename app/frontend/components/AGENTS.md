# `components/` — parts more than one page uses

- `Section` — a titled part of a page, given what `usePolled` returned. It shows "Loading…", or the problem
  above the last good answer, so its content only ever handles data.
- `ProposalCard` — what a person needs to judge an action: the ticket, the passage and the reason. Its `children` are
  the buttons, or what became of it. `TicketTitle` links to a ticket, and only over `https://`.
- `Age` — "5 minutes ago". Use it for every time that says how fresh something is.
- `MeetingList` — the newest meetings and their progress. It asks for its own data. Only the status page uses it, and T16's
  brief put it here.

A part that one page uses lives beside that page.
