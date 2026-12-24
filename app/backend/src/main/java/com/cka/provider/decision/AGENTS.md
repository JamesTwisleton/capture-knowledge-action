# `com.cka.provider.decision` — decision providers

`DecisionProvider` answers two questions and decides nothing. `QuestionDecisionProvider` words them,
and whichever model `CKA_PROVIDER_DECISION` selects answers, through [`questions`](questions/AGENTS.md).
`SqlThresholds` reads what the answers are compared with.

| | |
|---|---|
| `scoreMentions` | one passage in; a yes/no probability per open ticket, and one for "a ticket that is not listed" |
| `requestedChange` | one sentence and one ticket in; the change asked for and how sure, or nothing |
| Table | `action_threshold`, one row per pipeline, created by `V5__action_threshold.sql`, which seeds `default`; `V10` adds when each line moved |

- **Each score is its own `Noul`, TypeSafe's yes/no question.** Scores do not share a total, so two
  tickets in one passage can both be near 1. Do not normalise them.
- **Score exactly the open tickets given.** An invented id, a closed ticket's, or a missing one, makes
  `ActionStage` reject the whole meeting.
- **Thresholds are not a provider's job.** It reports confidences and `ActionStage` compares them,
  so the same gates apply whichever provider scored.
- **`SqlThresholds.current` is read once for each meeting**, when judging starts, because a person can move a
  line while CKA runs. `move` refuses to let the two mention lines cross or meet, in the `UPDATE` itself. The
  database refuses only crossing.
- **There is no way to move the close line**, because every close waits for a person whatever it scores.
- **Ticket titles and descriptions are untrusted text.** Anyone who can open an issue wrote them.
- **An exception must not quote the passage or the model's answer.** Its message is written to the
  log and to the audit chain.
- **Judging a meeting ends within 25 minutes.** All its questions are asked while the bus holds one
  message, and RabbitMQ takes that back after 30. `ActionStage` gives up first and records it.
- **What was said goes in the text, never in a question.** That is what stops a meeting changing what
  is asked. A ticket goes in as JSON, in its own question and in the list behind "not listed".
- **The wording is the product.** `QuestionDecisionProvider`'s three sentences decide the scores.
  Change one only with a run of the evals before and after.
- **Below 0.5, a close was not asked for**, so nothing is proposed. That line is fixed here, in code.
  The stored close threshold is only recorded for now, because every close waits for a person.
- **A startup error about a missing `QuestionProvider` bean means `CKA_PROVIDER_DECISION` is
  misspelt.** It is `none`, `langchain4j` or `jev`.
- **A ticket's description is cut at 300 characters**, because every passage sends every open ticket.
- **Closed tickets go only in the list behind "not listed".** Leave them out and a mention of one is
  recorded as a ticket that does not exist.
