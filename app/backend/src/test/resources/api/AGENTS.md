# The API contract, as example JSON

One file for each reply or request in T15's API. **The front end's mock serves these files, and
back-end tests compare real replies with them**, so a change here is a change to both sides. The
endpoints and their rules are in the [T15 brief](../../../../../../docs/delivery/briefs/T15.md).

| File | Endpoint | Built by |
|---|---|---|
| `status.json` | `GET /api/status` | T15 C |
| `meetings.json` | `GET /api/meetings` | T15 C |
| `note.json` | `GET /api/meetings/{chainId}/note` | T15 C |
| `chain.json` | `GET /api/meetings/{chainId}/chain` | T15 C |
| `unstored.json`, `unstored-retry-request.json` | `GET /api/captures/unstored`, `POST …/retry` | T09, exists |
| `actions.json` | `GET /api/actions`, and the reply to a decision | T15 B |
| `decide-request.json` | `POST /api/actions/accept`, `POST /api/actions/reject` | T15 B |
| `actions.json`, one item of it | The reply to `POST /api/actions/{id}/retry` and `…/dismiss`, which take `{}` | T17 |
| `failed-steps.json` | `GET /api/failed-steps`. One item of it is the reply to `POST …/{id}/retry`, `…/switch` and `…/dismiss`, which take `{}` | T17 |
| `work-items.json` | `GET /api/work-items` | T15 B |
| `unmatched-mentions.json` | `GET /api/unmatched-mentions`. One item of it is the reply to a link or a dismissal | T15 C, T23 |
| `link-request.json` | `POST /api/unmatched-mentions/{id}/link`. `…/dismiss` takes `{}` | T23 |
| `trust.json` | `GET /api/trust` | T15 C |
| `suggestions.json` | `GET /api/suggestions` | T23 |
| `thresholds.json`, `thresholds-request.json` | `GET /api/thresholds`, `PUT /api/thresholds` | T23 |
| `prompts.json`, `prompt-request.json` | `GET /api/prompts`, `POST /api/prompts` | T15 D, which adds them |
| `trial.json` | `GET /api/trial`, and the reply to `PUT /api/trial`, which takes `{"on": true}`. One of its meetings is the reply to `POST /api/trial/meetings/{chainId}/tickets`, which takes `{"tickets": ["142"]}` | T28 |
| `me.json` | `GET /api/me`, for an administrator. `role` is null for somebody nobody listed | T26 |
| `not-found.json` | Every refused request but a 401 or 403, as `application/problem+json` | T15 B |

- **The files tell one story**: two meetings, and seven actions in every state but two.
  Identifiers, titles and times agree across files, so a page can follow one to the next. `chain.json`
  is shortened to one of its meeting's actions.
  `status.json` is a later moment, when somebody has switched the decision provider off and GitHub is
  down, so that it shows all three states. `failed-steps.json` is a later moment too: judging the stand-up has
  failed, and a third meeting's note could not be written.
- **Accepting several at once is for comments only.** A request naming a close and anything else is a 400
  and decides nothing. Rejecting has no such rule.
- **An action's `state`** is `PENDING`, `ACCEPTED`, `REJECTED`, `APPLIED`, `FAILED`, `DISMISSED` or `ACCEPTED_IN_TRIAL`. Three have no
  example. `ACCEPTED_IN_TRIAL` means a person agreed, and nothing was or will be done to the ticket. `DISMISSED` is a failure a person gave up on. It keeps its `error`, and a meeting's `actions` do not
  count it. `ACCEPTED` means CKA is doing it now, because a person accepted or retried it, usually for about a second.
- **Retry and dismiss answer with the action as it now stands**, unless the request itself is refused. A retry
  that failed again is a 200, `FAILED` with the new reason. Neither changes `decidedBy`, which is who approved it: the chain says who retried or dismissed, and an action that has not failed is left alone.
  "Retry all" is one request for each failure on the screen.
- **A failed step is about a whole meeting**, or one entry in a list or the audit chain, and never about one ticket.
  Its `step` is `summarise`, `knowledge` (writing the note), `action` (judging), `audit` or `triage` (listing). Its
  `state` is `FAILED` or `RETRYING` in the list, and in a reply also `DONE` or `DISMISSED`.
- **A retry of a step is answered at once, as `RETRYING`**, because judging can take 25 minutes. Read the list
  again: the step is gone if it worked, and `FAILED` with the new reason if not.
- **"Switch provider" is `switchTo` or `whyNotSwitch`**, never both: the provider to offer, or the reason to show
  beside a grey button. On an action, `whyNotSwitch` is set when it is `FAILED`; no other tracker has the ticket.
- **`chainId` and `meetingTitle` are null on a failed step CKA cannot read.** It can only be dismissed.
- **The reply to a link does not say how the comment went.** That is an action like any other: read
  `GET /api/actions`. The mention is `LINKED` either way.
- **Moving a line names one line and `from`, where the person saw it.** If the line has moved since, or would
  cross or meet the other, the answer is a 409 and nothing moves. `close` cannot be moved.
- **To apply a suggestion, send its `to` and `from` back exactly as they came**: `to` as `mention` for
  `LOWER_THRESHOLD`, as `mentionFloor` for `RAISE_FLOOR`. `CHANGE_MODEL` has neither, and is done in the settings.
- **Show a suggestion's `caution` beside it**, as it is. It says how weak the evidence is.
- **A field is always present**, and `null` when it does not apply.
- **In `actions.json`, `decidedBy` null on an applied or failed action means CKA decided it by itself.** Somebody may
  have retried it. It is words to show, not an address to match: what an assistant decided says "an assistant for"
  and the name, here and in the chain.
  A pending *comment* whose `confidence` is at or above its `threshold` was held back: its meeting had
  used up its automatic comments, or somebody had turned that comment down before. A close always waits, however high its score.
- **Signed out, a read is an empty 401.** Without the role, or for any change when signed out, it is a 403 with
  Boot's own JSON.
- **`may` in `me.json` lists each request this person would not be refused**, as `METHOD /path`. Show a button if its
  request is there, and do not work it out from `role`.
- **An error has the body in `not-found.json` when CKA refuses the request**: any other 4xx, or a 502 or 503 with a reason. A 500 is
  Boot's own JSON, without `detail`. After one, read the list again: part of a request may have been done.
  `ResponseEntity.notFound().build()` sends an empty one, as `unstored/retry` does.
- **`inTrial` on an action or a mention** means that its meeting was in a trial, so that accepting, linking or retrying does
  nothing to a ticket, also when trial mode is off.
- **`trial.json` is what the example would be with trial mode on.** `listed` and `wouldHaveDone` are null together, until
  somebody who was in the meeting has listed its tickets, so that they cannot see CKA's answer first.
- Everything is invented. Never paste in a real meeting, ticket or link.
