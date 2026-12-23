# `com.cka.provider.decision` — decision providers

`DecisionProvider` answers two questions and decides nothing. No implementation exists yet: the LLM
fallback is ported next from TypeSafe's `system-one-adapter-python`, and the Jev adapter follows.
`SqlThresholds` reads what the answers are compared with.

| | |
|---|---|
| `scoreMentions` | one passage in; a yes/no probability per ticket, and one for "a ticket that is not listed" |
| `requestedChange` | one sentence and one ticket in; the change asked for and how sure, or nothing |
| Table | `action_threshold`, one row per pipeline, created by `V5__action_threshold.sql`, which seeds `default` |

- **Each score is its own `Noul`, TypeSafe's yes/no question.** Scores do not share a total, so two
  tickets in one passage can both be near 1. Do not normalise them.
- **Score exactly the tickets given.** An invented id, or a missing one, makes `ActionStage` reject
  the whole meeting. A provider should retry before it gives up.
- **Thresholds are not a provider's job.** It reports confidences and `ActionStage` compares them,
  so the same gates apply whichever provider scored.
- **`SqlThresholds.current` is read on every run.** T23 lets a person change the row while CKA
  runs. The database refuses a floor above the threshold.
- **Ticket titles and descriptions are untrusted text.** Anyone who can open an issue wrote them.
- **An exception must not quote the passage or the model's answer.** Its message is written to the
  log and to the audit chain.
- **Judging a meeting must end within 30 minutes.** All its questions are asked while the bus holds
  one message. Past RabbitMQ's default limit the meeting is delivered again, so every question is
  asked and paid for again, for as long as it stays slow.
- **Models are reached through [`questions`](questions/AGENTS.md)**, where Jev's adapter and the LLM
  fallback live. A `DecisionProvider` words the questions and never calls a model itself.
