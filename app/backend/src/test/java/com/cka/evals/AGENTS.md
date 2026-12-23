# `com.cka.evals`

The scoring behind [`evals/`](../../../../../../evals/AGENTS.md), which has the commands and the rules.

**It is under `src/test` so that it can never ship**, and can still call production code. It breaks
the "mirrors the main tree" rule for that reason. `Evals` and the classes it uses are a program run
by hand; the `*Test` classes beside them are ordinary tests that CI runs, and none calls a model.

| Class | Does |
|---|---|
| `Contender` | What you implement to be measured |
| `EvalSet`, `Key` | One half's tickets and passages; the answers, kept apart from them |
| `Run` | Asks a contender every question; the results file |
| `ProductionQuestions` | Production's `QuestionDecisionProvider` as a contender, with Jev or the LLM behind it |
| `Report`, `Interval` | Results file and key in, Markdown out; the statistics |
| `BlindCheck` | The sheet, and agreement with it |
| `TicketNumberMatch`, `TitleWords` | The two baselines without AI |

- **Adding a contender is one class and one line in `Evals.contenders`.** Call the production
  provider, so that what is measured is what runs. Its `version` names the model *and* the prompt:
  a version gets one held-out run. `calibrated()` is true if its scores claim to be probabilities.
- **`ProductionQuestions` holds no wording, and never may.** Whoever edits evals has seen the answers. The
  questions belong to `provider/decision`, whose author has not. Its version includes a fingerprint of
  that code, so a changed word is a new version and gets its own held-out run.
- **A price has to be in `ProductionQuestions` before its model can be run.**
- **Tests never read `app/.env` or call a real model.** `ProductionQuestionsTest` blocks every other host,
  because the shipped settings name the real Jev. Keep that, and break its code only with it in place.
- **A contender sees a passage and the tickets, nothing else.** Do not pass it an id or a half.
- **Tests use `SmallSet`, with figures worked out by hand.** Three need the answers and are skipped
  without them, which for now includes CI.
- **A failure message must not print an answer.** The person doing the blind check reads CI logs.
