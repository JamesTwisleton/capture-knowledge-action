# `com.cka.provider.decision.questions` — yes/no questions put to a model

`QuestionProvider.answer`: some text and yes/no questions in, a probability for each out, with the
model, tokens, latency and retries. It knows nothing of tickets, passages or thresholds. A
`DecisionProvider` words the questions; `ActionStage` compares the scores.

| | |
|---|---|
| Selected by | `cka.provider.decision` (`CKA_PROVIDER_DECISION`), **`none` by default** |
| `langchain4j` | `LlmQuestionProvider`, on the `ChatModel` that `cka.provider.llm=langchain4j` supplies |
| `jev` | `JevQuestionProvider`, on TypeSafe's HTTP API. Needs `TYPESAFE_API_KEY` |

- **`OtherQuestionProvider` finds the one that is not selected**, if its key or model is set up all the same, so a
  person can send it a meeting (T17). It builds one instead of declaring a bean, because there must be one
  `QuestionProvider` bean.
- **All or nothing.** Every question is answered or `UnansweredQuestionsException` is thrown. A
  missing answer read as 0 would silently say "not discussed". Never fill, clamp or drop one.
  `StrictAnswers` is that rule, for both.
- **`state` and the questions are untrusted.** A ticket's title is as hostile as a transcript.
  Nothing from outside goes in the system message or the schema: the model sees `q1`, `q2`…, not the
  caller's ids.
- **That is separation, not immunity.** A model can still be persuaded by what it reads.
- **`UnansweredQuestionsException`'s message is safe to log; its cause may not be.** The cause can
  hold the vendor's error body. LangChain4j also logs that body itself, at WARN, before each repeat.
- **`retries` counts corrections only for the LLM.** LangChain4j repeats timeouts, 429 and
  5xx itself (twice by default) and does not say so. `latency` includes them.
- **`checkHealth()` is a paid call**, and a slow one if the model hangs: three attempts of
  `LLM_TIMEOUT_SECONDS` (180) each, or about 90 seconds in all for Jev. `ProviderChecks` allows for both.
- **A failed call reports no cost.** The exception carries no tokens, though attempts were paid for.
- **An LLM's probabilities are not calibrated.** Live, nearly every score is close to 0 or 1. Do not tune a threshold on one provider and use it on the other.

## What to know about Jev

- **A wrong answer is an exception at once.** Jev holds no conversation, so there is nobody to
  correct. Only a lost connection, a timeout, 408, 429 and 5xx are tried again, twice at most.
- **Errors never include Jev's response body.** They hold the status, the request id, and
  `error_type` if it looks like a code (`[a-z_]+`).
- **There is no instruction channel.** The text goes in `state` and each question in its own
  `instructions`. A hostile ticket title is therefore *in* an instruction. TypeSafe says each question is
  judged alone; one live test agrees.
- **The version is pinned.** `jev-latest` moves, and a threshold belongs to the version it was
  measured on. Check the evals before changing `JEV_MODEL`.
- **Limits**: 64,000 tokens for a request, 32,000 for the text and any one question. Too many is a
  400 `max_tokens_exceeded`. There is no limit on the number of questions, so there are no batches.

## What was ported, and what was not

The contract is TypeSafe's [`system-one-adapter-python`](https://github.com/typesafe-ai/system-one-adapter-python)
v0.2.1, commit `e1d4cc9` (MIT, Copyright (c) 2026 TypeSafe AI). Kept: strict validation, corrective retries that send the error back, no retry for a
refusal or a cut-off answer, unknown tokens staying unknown. The main changes:

| Upstream | Here | Why |
|---|---|---|
| `Noul`, `Choice`, `Score` | `Noul` only, as a probability | The T08 brief asks independent yes/no questions |
| Questions are schema descriptions | Questions are data in the user message | They contain ticket text |
| Ids are the schema's keys | `q1`, `q2`… | Same reason |
| One request, however long | Batches of 50 | One bad answer repeats the whole request |
| No corrective retries unless asked | Two | The brief wants a retry, then a visible failure |
| Strips a Markdown fence around the answer | Sends it back | The schema already forbids one |
| Accepts an answer with no stop reason | An exception | It cannot be told from a cut-off one |
| Every attempt kept for debugging | Not kept | It would hold the transcript |
