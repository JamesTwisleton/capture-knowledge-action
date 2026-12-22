# `com.cka.evals`

The scoring behind [`evals/`](../../../../../../evals/AGENTS.md), which has the commands and the rules.

**It is under `src/test` so that it can never ship**, and can still call production code. It breaks
the "mirrors the main tree" rule for that reason. `Evals` and the classes it uses are a program run
by hand; the `*Test` classes beside them are ordinary tests that CI runs, and none calls a model.

| Class | Does |
|---|---|
| `Contender` | What you implement to be measured |
| `Run` | Asks a contender every question; the results file |
| `Report`, `Interval` | Results file and key in, Markdown out; the statistics |
| `BlindCheck` | The sheet, and agreement with it |
| `TicketNumberMatch` | The no-AI baseline |

- **Adding a contender is one class and one line in `Evals.CONTENDERS`.** Call the production
  provider, so that what is measured is what runs. Its `version` names the model *and* the prompt.
- **A contender sees a passage and the tickets, nothing else.** Do not pass it an id or a half.
- **Tests use `SmallSet`, or check shape only.** A failure message must not print an answer: CI logs
  are read by the person doing the blind check.
