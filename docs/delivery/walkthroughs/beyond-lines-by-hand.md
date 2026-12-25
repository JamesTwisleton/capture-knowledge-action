# Beyond scope: setting the lines by hand

In no ticket. Builds on [suggestions](T16-E2.md) and [moving a line](T23-3.md). Nothing may depend on it.

## The brief

**If you close this unmerged, you lose** the only way on screen to move a line back, or to one that CKA has not
suggested. Everything else works as before.

**Purpose.** Two scores decide what CKA does with a ticket it thinks was mentioned. From 90% it comments by itself, and
below 50% it shows you nothing. Until now the page could only agree to a move that CKA suggested.

**What changes when this merges.** Triage gets a section for administrators, "How sure CKA must be". They choose a place for
a line, see what the last 30 days would have been like, and only then can press the button.

![Choosing another place for a line, on an iPhone](images/beyond-lines-iphone.png)

**What pressing it does.** Nothing is sent. From the next meeting CKA comments by itself on more or fewer tickets, or shows
you more or less. Your name, the old place and the new one go in the audit trail.

**Risks, and what limits each**

| Risk | Limit |
|---|---|
| Closes become automatic | Impossible from here. There is no control for them, the back end refuses to move their line, and a close waits for a person whatever its score; tested |
| CKA posts bad comments that nobody checks | You see how many were rejected in that range before you can press; tested. The page does not offer less than 50% |
| You hide tickets that matter | You see how many comments and mentions nobody would have seen; tested |
| You are flooded | **CKA cannot say how many more it would show you**, because it proposed only what reached the line at the time. The page says so, and shows what it has from when the line was lower |
| You decide from an old page | The move carries where you saw the line. If it is elsewhere now, nothing moves; tested. The counts are as old as your choice: choose again to count again |

**Proof.** Each claim marked tested has a test that was seen failing with the code broken; the table is in the PR.
**Not run:** a real iPad or iPhone, or a real history. The numbers in the tests are invented.

**A question for you: is 50% the right lowest place for commenting without asking?** Below it, CKA thinks a comment more
likely wrong than right. I suggest yes. Only the page stops there. The back end takes any value above the lower line, so a
program could go lower.

**Say it in your own words to merge:** why the page cannot tell you what lowering the second line would show you.

## The idea that matters

**It is a look back, not a forecast.** The same talk, scored the same, would have been treated differently. The next 30
days will hold other meetings. A few comments in the range say very little, which is why the numbers are shown and not
turned into advice.

## Reading order

1. `Verdicts.commentsBetween` and `mentionsBetween`: what is counted. `CalibrationService.preview` asks for them.
2. `app/triage/lines.tsx`: `usePreview`, then `wouldHave`, which puts it in words.
3. `CalibrationServiceTest.previewsAMove`, then `tests/lines.spec.ts`.

## What it reads, writes, stores and sends

| | |
|---|---|
| Reads | `/api/thresholds` every 3 seconds, and `/api/thresholds/preview` when somebody chooses a place. Only administrators may |
| Writes | `PUT /api/thresholds`, which already existed |
| Stores | One entry in the audit trail for each move, as before |
| Sends | Nothing |

## Still weak

- **It counts answers given through an assistant** together with people's own, and says so.
- **A recording captured again counts twice**, because CKA judged it twice.
- **It counts every model's scores**, so after a change of model, part of the look back is about the old one.
- **Moving a line starts the count for suggestions again**, so CKA is quiet about that line for a while.
- **No screen lists who moved a line.** It is in the audit table.
- **It counts comments beyond the limit of ten for each meeting**, and says that there is a limit.

## Check yourself

1. You lower the first line to 70%. Two comments scoring 75% are waiting. What happens to them?
2. A close scores 99%. Which line lets CKA do it by itself?
3. Nothing scored between 80% and 90% in 30 days. Is moving the line to 80% safe?

<details><summary>Answers</summary>

1. Nothing. They still wait for you.
2. None. Every close waits for a person.
3. Nobody knows. There is no evidence either way.

</details>
