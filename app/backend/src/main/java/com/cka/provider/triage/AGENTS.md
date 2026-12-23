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
- **The pipeline adds rows; only a person's decision moves one on.** A row that exists wins, so an event
  may arrive twice, or late, without undoing a decision. Never turn those inserts into updates.
- **`decide` and `finish` each check the state in the `UPDATE` itself.** Reading it first would let two
  clicks both find it `PENDING`.
- **A held-back comment is one whose confidence reached its threshold and still waited.** Nothing marks
  it, because the two stored numbers say so.
- **`decided_in_bulk` is stored and not sent.** T23 reads it.
- **`page_id` is stored and not sent either.** A browser names a meeting, never a path.
