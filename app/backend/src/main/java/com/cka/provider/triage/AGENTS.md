# `com.cka.provider.triage` — what people see and decide on

`TriageStore` (T15): the present state of meetings, actions and unmatched mentions, on the shared SQL
foundation in [`com.cka.persistence`](../../persistence/AGENTS.md). The audit chain is the history, and
holds the ticket and the passage only as words, so it cannot answer "what is waiting?".

| | |
|---|---|
| Tables | `meeting`, `action`, `unmatched_mention`, created by `V8__triage.sql` |
| Filled by | [`TriageRecorder`](../../pipeline/TriageRecorder.java), from the bus |
| Read by | T15's endpoints. The records here **are** their JSON; the examples in `src/test/resources/api` are the contract, and `TriageRecorderTest` compares the two |

- **There is no interface**, as with `SqlThresholds`: nobody substitutes it, and it is always on.
- **An event never changes what a person decided.** It may arrive twice or late, and once events survive a
  restart (T27) a meeting may be judged again. The row that exists wins, with one exception: an applied action replaces a
  proposal or a failure nobody decided on, because the comment is on the ticket.
- **Only `TriageService` calls `decide` and `finish`**, so that a decision is never saved without its audit
  entry.
- **`decide` and `finish` each check the state in the `UPDATE` itself.** Reading it first would let two
  clicks both find it `PENDING`.
- **A held-back comment is one whose confidence reached its threshold and still waited.** Nothing marks
  it, because the two stored numbers say so.
- **`decided_in_bulk` is stored and not sent.** T23 reads it.
- **`page_id` and `page_location` are stored and not sent either.** A browser names a meeting, never a
  path. Part C reads the note by the first, and an accepted comment needs the second. The second is null
  if the meeting's own row could not be written: accepting must then fail with a reason, not a 500.
- **A meeting's note is the latest one announced**, because a repeated step writes the note again.
