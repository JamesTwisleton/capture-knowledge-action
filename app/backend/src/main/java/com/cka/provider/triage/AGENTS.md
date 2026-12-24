# `com.cka.provider.triage` — what people see and decide on

`TriageStore` (T15): the present state of meetings, actions and unmatched mentions, on the shared SQL
foundation in [`com.cka.persistence`](../../persistence/AGENTS.md). The audit chain is the history, and
holds the ticket and the passage only as words, so it cannot answer "what is waiting?".

| | |
|---|---|
| Tables | `meeting`, `action`, `unmatched_mention`, created by `V8__triage.sql`; `V9` adds a mention's floor, and `V12` whether an assistant decided |
| Filled by | [`TriageRecorder`](../../pipeline/TriageRecorder.java), from the bus |
| Read by | T15's endpoints. The records here **are** their JSON; the examples in `src/test/resources/api` are the contract, and `TriageRecorderTest` compares the two |

- **There is no interface**, as with `SqlThresholds`: nobody substitutes it, and it is always on.
- **An event never changes what a person decided.** It may arrive twice or late, and a meeting cut off
  by a restart is judged again (T27). The row that exists wins, with one exception: an applied action replaces a
  proposal or a failure nobody decided on, because the comment is on the ticket.
- **Only `TriageService` calls `decide`, `resolve`, `addLinked`, `finish`, `retry` and `dismiss`**, so that a decision is never saved without its audit
  entry.
- **`decide`, `resolve`, `finish`, `retry` and `dismiss` each check the state in the `UPDATE` itself.** Reading it first would let two
  clicks both find it waiting.
- **A held-back comment is one whose confidence reached its threshold and still waited.** Nothing marks
  it, because the two stored numbers say so.
- **A comment made by linking a mention carries the mention's score and the floor it had reached**, never
  the comment line. So its confidence is at or above its threshold too, and `CalibrationService`
  leaves out both kinds by that rule: the line did not hold them back.
- **`Verdicts` reads back what people decided**, for calibration, and writes nothing. What an assistant decided is
  left out: it could otherwise support a suggestion, or stop one (T18). It takes any decided comment
  that is not `REJECTED` as accepted, so a later state must keep `decided_by`, `decided_at` and `decided_in_bulk`.
- **`decided_in_bulk` is stored and not sent.**
- **`page_id` and `page_location` are stored and not sent either.** A browser names a meeting, never a
  path. Part C reads the note by the first, and an accepted comment needs the second. The second is null
  if the meeting's own row could not be written: accepting must then fail with a reason, not a 500.
- **A meeting's note is the latest one announced**, because a repeated step writes the note again.
- **`DeletedMeetings` knows every table that holds a meeting's words.** A new table that does goes there, and
  `MeetingDeletionTest.everyTableIsKnown` fails until somebody has decided.
- **Each deletion is also in a file** (`cka.deleted-meetings.file`), outside the database and the vault and never in
  their backup. A restored database does not know what was deleted after it was saved, and the file does.
