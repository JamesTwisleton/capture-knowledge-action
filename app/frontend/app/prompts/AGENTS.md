# `app/prompts/` — the prompts page

What the AI model is told for each type of meeting. `page.tsx` lists them, and `editor.tsx` writes the next version.

- **Nothing is replaced.** Saving adds a version, and an earlier text is put back by saving it again. There is no other way
  to change one, because each note says which version made it.
- **The meeting's name is the key, and must match exactly.** So a new prompt offers the names of recent meetings that have none.
- **The list is read every 3 seconds, and must never touch what somebody is writing.** If a newer version arrives
  meanwhile, it is shown beside it.
- The tab is shown only to somebody who may read the prompts: `needs` in [`nav.tsx`](../nav.tsx).
