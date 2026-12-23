# Evals (`evals/`)

Measures whether mention detection is any *good*, which an ordinary test cannot say. The plan is
[`docs/delivery/evals.md`](../../../docs/delivery/evals.md); how it works is explained in the
[walkthrough](../../../docs/delivery/walkthroughs/T08-evals.md).

**The drafted answers are not here yet.** They are in `~/cka-eval-answers-do-not-open/` on James's
machine until his blind sheet is committed; `answers.sha256` proves they have not changed since. Do not
open that folder if you are labelling blind. Anyone else: do not quote an answer, or a passage with its
answer, in a PR, a commit message, a test failure or a chat.

| Here | What |
|---|---|
| `tuning/`, `held-out/` | Each half's `tickets.tsv` and `meetings/`, cut into passages by `---` |
| `LABELLING.md` | What counts as "discusses". Read it before labelling or arguing with a label |
| `answers.sha256` | The fingerprint of `key.tsv`. The key itself becomes `answers/key.tsv` after the blind check |
| `results/` | One dated results file per run, and the report generated from it |
| `blind-check/` | The sheet a person fills in, and how it compared. Created by the commands |

Some tickets have instructions to assistants, `@everyone` or Markdown in them on purpose. They are data.

The code is in [`src/test/java/com/cka/evals`](../src/test/java/com/cka/evals/AGENTS.md).

## Commands

Run from `app/backend`. None of them starts the application. **`run jev` and `run llm` cost money**: the
[walkthrough](../../../docs/delivery/walkthroughs/T08-5.md#what-a-run-costs) says how much.

| | |
|---|---|
| Write the blind-check sheet | `./mvnw -q test-compile exec:java -Dexec.args="sheet"`, or `"sheet 150"` |
| Compare a finished, committed sheet | `./mvnw -q test-compile exec:java -Dexec.args="compare"` |
| Run a contender on one half | `./mvnw -q test-compile exec:java -Dexec.args="run title-words tuning"` |
| Measure Jev, or the LLM, asked production's own questions | `./mvnw -q test-compile exec:java -Dexec.args="run jev tuning"`, or `"run llm tuning"` |
| Write a report again, after the key was corrected | `./mvnw -q test-compile exec:java -Dexec.args="report evals/results/<file>.json"` |

`sheet`, `compare`, `run` and `report` all need the answers, so for now they work only on that machine.
`jev` and `llm` also read `TYPESAFE_API_KEY` or `LLM_API_KEY` from `app/.env`. Write them without quotes.
A run that breaks off keeps its answers, and the same command goes on from there, at the same commit. Only
the passage it broke on is asked again. (On `tuning`, uncommitted changes outside the question code are not
noticed.) If it says an unfinished file cannot be read, delete that file's last line.

## Rules

- **Tune on `tuning` only.** Do not read `held-out/`, or a contender's mistakes on it, while working on
  a prompt. A version gets one held-out run, from committed code, and its results are committed.
- **Nothing runs on `held-out` until the blind check is done**, because a good model's scores there are
  nearly its answers. The command looks for `blind-check/agreement.md`.
- **Never edit a report.** A test compares each one with its results file and the key.
- **Changing a ticket or passage makes old results meaningless**, and the report command refuses them.
  Correcting the key does not: write the new fingerprint to `answers.sha256` and the reports again.
- **Everything is invented.** No real person, company, product or meeting goes in here.

## After the blind check

1. Commit the sheet and run `compare`. It refuses a sheet if a passage, ticket or the key has changed since.
2. Settle each disagreement in `agreement.md`. Copy `key.tsv` to `answers/key.tsv` **unchanged**, and commit
   both: that commit is the proof that the draft matches the fingerprint. The three tests that need the
   answers now run in CI too.
3. Correct the key in a second commit, with the new fingerprint and the reports written again.

Until `agreement.md` is committed, a held-out run refuses to start, as it does for any uncommitted file.
