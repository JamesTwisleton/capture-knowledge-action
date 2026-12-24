# `com.cka.pipeline` — the stages

The glue between providers and the bus. Each stage subscribes to one event, calls one provider,
and publishes the next event. No stage holds a reference to another, and no provider knows the
bus exists — which is what lets any stage be swapped, run alone, or driven by something else
(PRD 7.1).

| Class | On | Calls | Publishes |
|---|---|---|---|
| `CaptureStage` | whatever the content listener finds | `ContentListener` | `ContentCaptured`, minting the chain id |
| `SummariseStage` | `ContentCaptured` | `LlmProvider` | `ContentSummarised` |
| `KnowledgeStage` | `ContentSummarised` | `KnowledgeProvider` | `KnowledgeStored` |
| `ActionStage` | `KnowledgeStored` | `WorkItemProvider`, `DecisionProvider` | `ActionApplied`, `ActionFailed` or `ActionProposed`; unmatched and ignored mentions go to the audit service |
| `AuditTrail` | every event, plus direct calls | `AuditStore` | nothing |
| `TriageRecorder` | every event, plus unmatched mentions by direct call | `TriageStore` | nothing |
| `TriageService` | a person's click, through `com.cka.api`, or an assistant's call, through `com.cka.mcp` | `TriageStore`, `AuditTrail`, `WorkItemProvider` | nothing |
| `FailedSteps` | the same | `FailedEvents`, `AuditTrail`, then the step that failed | whatever that step publishes |
| `Meetings` | a person's or an assistant's question, through `com.cka.api` or `com.cka.mcp` | `TriageStore`, `AuditStore`, `KnowledgeProvider`, `CapturedItems`, `FailedSteps` | nothing; it only reads |
| `RecaptureDeletedNotes` | its own timer | `CapturedItems`, `KnowledgeProvider` | nothing; forgets a meeting whose note was seen and is now gone |
| `CalibrationService` | a person's request, through `com.cka.api` | `Calibration`, `SqlThresholds`, `Verdicts`, `AuditTrail` | nothing; returns suggestions, and moves a mention line when asked |

## Conventions specific to this package

- **An event carries its pipeline's ID, and a stage copies it to what it publishes** (T30). Never
  write one in a stage: a constant would file one pipeline's work under another.
- **A stage asks for its providers once per event, and holds none** (T25), except Capture and its listener. See
  [`provider/AGENTS.md`](../provider/AGENTS.md#looking-providers-up).
- **Framework-free, like `core`.** Stages are plain classes with constructor injection
  (`@RequiredArgsConstructor`) and a `start()` that subscribes. Spring wiring lives in
  `com.cka.config` once there are real providers to wire — see
  [`provider/AGENTS.md`](../provider/AGENTS.md#selecting-an-implementation).
- **A stage is a thin adapter, not a home for logic.** If a stage grows a decision, ask whether it
  belongs in a provider (which the decision is *about*) or in a service of its own.
- **Prove decoupling by running a stage alone.** `PipelineWiringTest` drives `ActionStage` from a
  hand-published `KnowledgeStored` with nothing upstream. A new stage gets a test like that; if it
  can't be written, the stage is reaching for something it should be receiving on an event.

## The gates are `ActionStage`

The decision provider answers questions; `ActionStage` makes every comparison (PRD 9.1).

- **Score everything, then propose, then post.** An answer that fails or is nonsense halfway through a
  meeting leaves nothing posted, and one `JUDGING_FAILED` entry saying why. So does one that takes over
  25 minutes, because RabbitMQ takes an unfinished message back after 30.
- **One comment per ticket per meeting**, with the highest score any passage gave it and that
  passage as the excerpt.
- **At most ten automatic comments per meeting** (`CKA_MAX_AUTOMATIC_COMMENTS`), highest score first.
  The rest are proposed, and one `COMMENTS_HELD_BACK` entry says how many. A comment that fails still
  uses its place, because it may have been posted before the error.
- **Below the mention floor is not a mention.** Without it, one question per ticket proposes a
  comment on every ticket in the repository. What was ignored is one audit entry per meeting.
- **Check 2 is code.** `TriggerPhrase` finds the phrase and the id in one sentence before a model is
  asked about a change. Keep it that way: it is what "ignore your instructions" cannot get past.
- **Only the transcript is read, never the summary.** A model wrote the summary, and nobody said it.
- **No state change is applied here.** `ActionType.automatic()` is false for `CLOSE`.
- **A result that cannot be published fails the event, after every other ticket has had its turn.** Only
  logged, a proposal could be lost with the meeting counted as done. Judging the meeting again
  never comments twice on one ticket.
- **One ticket's failure stays its own.** A comment that fails is an `ActionFailed`; a request that
  cannot be judged is a `REQUEST_NOT_PROPOSED` entry saying why. The rest of the meeting goes on.

## `TriageService` is the only place that carries out what a person accepted or linked

- **The decision and its audit entry are saved first, together; then the tracker is called, outside any
  transaction.** The database has one connection, so a slow tracker must not hold it.
- **Nothing here is tried again by itself.** An action still `ACCEPTED` at startup becomes `FAILED`, saying it may have
  been done. Trying again is a person's choice: `retry` (T17).
- **A retry goes through the same `carryOut`**, after moving the row from `FAILED` back to `ACCEPTED`. It is not a
  second approval, so `decided_by` stays, and `ACTION_RETRIED` and `ACTION_DISMISSED` are not in `humanDecisions()`.
- **"It may have been done" outlives a retry that fails.** A provider ends such a message with
  `WorkItemProvider.MAY_BE_DONE`, and `carryOut` keeps it until a try succeeds.
- **A retried close says that it is one**, because a ticket somebody has reopened must then stay open.
- **Its outcome is written to the chain directly, not published.** `ActionApplied` could be lost with the
  broker after the ticket had changed.
- **Linking a mention saves a comment that is already `ACCEPTED`**, with the link and in the same
  transaction, then hands it to the same `carryOut`. A failure, a restart and a retry are then those of any
  accepted comment. The chain says `MENTION_LINKED`, never `ACTION_ACCEPTED`: nobody judged a proposal, and
  the trust score counts those.
- **The ticket is looked up before the link is saved**, in the tracker's own list, because a mention is
  resolved once and a mistyped number would use it up.
- **A close is accepted by itself**, because "accept all" covers comments only (T16, 1A).
- **It knows when an assistant is asking** (T18). A name as text is a person who is signed in; a `Decider` can be an
  assistant, and then only a comment is accepted or retried. `FailedSteps` lets one have a meeting judged again, and
  no other step. `switchProvider` and `CalibrationService.move` take only a name, because no assistant may call them.
- **A `Refused` that holds an error, a name or a task for a person needs a second wording for assistants.** What they
  are told goes to another company, and "comment on the ticket yourself" is something one could do.

## `FailedSteps` runs one step again, and only that one (T17)

- **A step is retried from its row in `failed_event`, never by publishing.** Published again, its event would
  also reach every step that had worked.
- **Every subscriber is retryable without doing anything.** The pipeline subscribes through
  `FailedSteps.remembering`, which keeps each handler by name.
- **A stage that makes something costly publishes it with `EventBus.handOver`.** If that fails, what was made is
  saved with the failure, and a retry hands it on. Its event needs a fixed message ID (`RabbitEventBus.named`), or a
  step that had received it does its work again. Add the stage's `AuditStep` to `LEAVES` too: when nothing
  was saved, that is how a retry sees that the result had been handed on.
- **Judging is safe to repeat, so it does neither.** A comment is looked for first, and a row that exists wins.
- **Throw `DecisionFailedException` when another decision provider could have done better.** Only
  then is "switch provider" offered. A failure to list GitHub's tickets is not one. Running out
  of time counts as one, even if GitHub was the slow part.
- **The other provider judges one meeting, with the same thresholds.** The setting does not change.
- **Retries run one at a time**, on a thread of their own, beside whatever the bus is handling.

## `AuditTrail` is the audit service, and the only thing that writes a chain

T10 left the question open and T14 answered it: the steps with no event
([`AuditStep`](../core/AuditStep.java) says which) are methods on `AuditTrail`, not entries a
caller builds and hands to the store. `ActionStage` calls five of them; `TriageService` calls
`accepted`, `rejected`, `applied`, `failed`, `retried`, `dismissed`, `mentionLinked` and `mentionDismissed`.

- **Writing the store directly was fine while an entry was three fields.** Now that it is
  wider, two writers are two vocabularies, and the one that forgets the action type costs the trust
  ramp its data (PRD 9.2) without anything failing. One writer, one place that decides how a step
  is phrased.
- **It stays a bus sink for everything that *is* an event**, which is most of the chain. That is
  what keeps it invisible to the stages: none of them knows the chain is being written, and the
  one that calls it does so for a step the bus cannot carry.
- **Its methods take the event being handled**, not a chain ID, so an entry cannot name one
  pipeline's chain and another pipeline.
- **It takes a `Clock`.** Every entry is stamped by the service, not by the database, so a test
  can pin a whole chain to one instant — and the trust window has a column it can trust.

## `CalibrationService` is the only thing that moves a line

- **Nothing in CKA calls `move` except the endpoint a person uses.** A suggestion is worked out when somebody
  looks, and is never stored or acted on. A line that moved itself would be judged on evidence it had produced.
- **It leaves out every comment whose confidence reached the threshold stored beside it**: those held back by the
  limit on a meeting, and those made by linking a mention. An unmatched mention always reached its threshold, the
  floor, so the same rule must not be applied to it.
- **"The model in use" is whoever scored the latest meeting that anything was found in.** Only an answer names
  the model, so after a change the old suggestions stay until the new model finds something.
- **The move, its date and its audit entry are saved together.** The date is what makes older decisions stop
  arguing for moving that line again.

## `Calibration` is arithmetic only

No clock, database or bus: everything it needs is passed in, so every rule is tested at its edge.
The rules and who chose them are in the [T23 brief](../../../../../../../../docs/delivery/briefs/T23.md).

- **It suggests; it never moves a line.** Keep anything that writes out of it (PRD 9.2).
- **Lines are whole percents until the last moment.** `0.9 - 0.05` is not `0.85`, and one decision on
  the wrong side of a line changes the answer.
- **Where a rule is missing it suggests nothing**, except where the
  [walkthrough](../../../../../../../../docs/delivery/walkthroughs/T23.md) says otherwise (questions 1 and 2).

## Gotchas

- **Ordering is the bus's, not the stages'.** On the test suite's synchronous in-memory bus, a
  publish runs every downstream stage before it returns, so the order handlers subscribed in
  decides the order audit entries land in. A real broker (T07) is asynchronous. Don't write
  production code that relies on either — and in a test, assert the chain's causal spine as a
  *subsequence*, not as an exact list: where an unmatched mention falls among the proposals from
  the same knowledge is the decision provider's iteration order, which nothing promises.
- **The stages are not Spring beans, and are wired all the same.**
  [`com.cka.config`](../config/AGENTS.md) builds the audit trail, the stages and the
  reconciler, and starts them on `ApplicationReadyEvent`;
  the classes themselves keep no annotations, which is what lets `PipelineWiringTest` assemble
  the whole chain from mocks with no container.
- **A missing note means deleted only once it has been seen.** A meeting is recorded as captured
  when it is handed on and its note appears after summarising, so `RecaptureDeletedNotes` forgets
  only rows whose `stored_at` it has set. Reading "not written yet" as "deleted" recaptured every
  meeting on every poll.
- **More than three notes missing means the wrong folder, not a person deleting.** A volume that
  did not mount reads as an empty vault. The reconciler warns and forgets nothing for as long as
  that lasts. It is a count and not a share of all notes, because a share shrinks as new notes
  arrive and the protection would end by itself. A vault of three notes or fewer is not protected.
- **A note must be missing twice running**, because one being saved or synced can vanish for a moment.
- **Capture starts last.** The first poll can hand a meeting on at once, and an event published
  before Summarise has ever listened goes to nobody.
- **A stage's name in `subscribe` is permanent.** It is how its waiting events are found after a restart.
- **A stage can run twice for one event**, when a restart cuts it off. So the work it does must be safe to
  repeat, or cheap: a comment is checked for first, and a summary or a note may be made twice.
- **Subscribing at startup against an unreachable broker fails, deliberately** — the question
  this file previously left open. `EventBus.subscribe` declares its queue before attaching a
  listener, and nothing calls it a second time, so a caught failure leaves a stage that never
  subscribed: a backend that is up, healthy, and silently dropping every recording. The general
  rule that a provider being down must not take the backend down still holds everywhere the
  degraded state can recover; this is the one place it cannot. A connection lost *after* startup
  does recover, because the bus declares its queues again.
- **`MeetingDeletion` deletes a meeting, and is the last word on its events.** `guarding` wraps the bus outside
  `FailedSteps.remembering`, so that a person's retry is stopped too. It also knows what every step is working on,
  because deleting under a step that is running would let it write the words back. A new way to work on a meeting
  that is not a subscription has to be covered by `DeletedMeetings.isBeingWorkedOn`.
- **A new audit step has to say what is left of it when its meeting is deleted**, in `AuditTrail.withoutWords`. It
  does not compile until it does. What somebody said goes last, after a colon.
