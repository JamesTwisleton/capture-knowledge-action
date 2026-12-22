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

Run from `app/backend`. None of them starts the application.

| | |
|---|---|
| Write the blind-check sheet | `./mvnw -q test-compile exec:java -Dexec.args="sheet"`, or `"sheet 150"` |
| Compare a finished, committed sheet | `./mvnw -q test-compile exec:java -Dexec.args="compare"` |
| Run a contender on one half | `./mvnw -q test-compile exec:java -Dexec.args="run title-words tuning"` |
| Write a report again, after the key was corrected | `./mvnw -q test-compile exec:java -Dexec.args="report evals/results/<file>.json"` |

`sheet`, `compare`, `run` and `report` all need the answers, so for now they work only on that machine.

## Rules

- **Tune on `tuning` only.** Do not read `held-out/`, or a contender's mistakes on it, while working on
  a prompt. A version gets one held-out run, from committed code, and its results are committed.
- **Never edit a report.** A test compares each one with its results file and the key.
- **Changing a ticket or passage makes old results meaningless**, and the report command refuses them.
  Correcting the key does not: update `answers.sha256` and write the reports again.
- **Everything is invented.** No real person, company, product or meeting goes in here.

## After the blind check

Commit the sheet, run `compare`, settle each disagreement in `agreement.md`, then copy `key.tsv` to
`answers/key.tsv` and commit both. From then on the three tests that need the answers run in CI too.
