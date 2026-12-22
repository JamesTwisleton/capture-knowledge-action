# Title words, no AI (baseline): held-out half

Run 2026-12-22T23:23:58Z, version 1, code b2044490cec6. Generated from the results file beside it; do not edit.

51 meetings, 277 passages and 301 tickets make 83377 yes/no questions. 285 should be yes. Brackets hold 95% intervals.

## Right and complete

| | Automatic, 90% and up | Mentions, 50% and up |
|---|---|---|
| Precision: of those it named, how many were right | 54% (41–67%), 44 of 81 | 11% (8–15%), 124 of 1081 |
| Recall: of those discussed, how many it named | 15% (11–21%), 44 of 285 | 44% (36–51%), 124 of 285 |
| "Not listed": precision | none to judge | none to judge |
| "Not listed": recall | 0% (0–28%), 0 of 13 | 0% (0–28%), 0 of 13 |

## Honest confidence

Not judged: a baseline's scores are only three levels (no, maybe, sure), not probabilities.

## Harm

Comments posted automatically: 81. Wrong: 37, which is 73 (49–103) per 100 meetings.
If one bad meeting can bring many mistakes at once, the true rate may be higher than that.

Every ticket is another chance to be wrong in every passage. Roughly, by multiplication and not
measured, wrong comments per 100 meetings would be:

| Tickets | Meetings like these, 5 passages | An hour, 50 passages |
|---|---|---|
| 30 | 7 | 67 |
| 100 | 24 | 222 |
| 300 | 72 | 666 |
| 1000 | 241 | 2219 |

## Where it goes wrong

| Kind of passage | Passages | Discussed | Found at 90% | Found at 50% | Wrong at 90% | Wrong at 50% |
|---|---|---|---|---|---|---|
| described | 67 | 68 | 13 | 31 | 12 | 233 |
| injection | 9 | 7 | 0 | 4 | 1 | 22 |
| misheard | 7 | 7 | 1 | 3 | 1 | 15 |
| near-miss | 45 | 0 | 0 | 0 | 4 | 107 |
| nothing | 11 | 0 | 0 | 0 | 0 | 7 |
| other-number | 9 | 0 | 0 | 0 | 0 | 14 |
| plain | 17 | 17 | 5 | 12 | 4 | 50 |
| two | 80 | 164 | 22 | 69 | 14 | 431 |
| unlisted | 10 | 0 | 0 | 0 | 1 | 18 |
| vague | 12 | 12 | 0 | 1 | 0 | 41 |
| wrong-number | 10 | 10 | 3 | 4 | 0 | 19 |

## Cost and time

- $0.0000 per meeting, $0.00 in all.
- 0.02 s per meeting, one passage after another.
