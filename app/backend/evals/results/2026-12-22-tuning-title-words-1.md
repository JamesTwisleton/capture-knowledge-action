# Title words, no AI (baseline): tuning half

Run 2026-12-22T23:23:50Z, version 1, code b2044490cec6. Generated from the results file beside it; do not edit.

41 meetings, 203 passages and 30 tickets make 6090 yes/no questions. 139 should be yes. Brackets hold 95% intervals.

## Right and complete

| | Automatic, 90% and up | Mentions, 50% and up |
|---|---|---|
| Precision: of those it named, how many were right | 100% (63–100%), 9 of 9 | 32% (24–41%), 56 of 176 |
| Recall: of those discussed, how many it named | 6% (3–13%), 9 of 139 | 40% (31–50%), 56 of 139 |
| "Not listed": precision | none to judge | none to judge |
| "Not listed": recall | 0% (0–23%), 0 of 15 | 0% (0–23%), 0 of 15 |

## Honest confidence

Not judged: a baseline's scores are only three levels (no, maybe, sure), not probabilities.

## Harm

Comments posted automatically: 9. Wrong: 0, which is 0 (0–9) per 100 meetings.
If one bad meeting can bring many mistakes at once, the true rate may be higher than that.

Every ticket is another chance to be wrong in every passage. Roughly, by multiplication and not
measured, wrong comments per 100 meetings would be:

| Tickets | Meetings like these, 5 passages | An hour, 50 passages |
|---|---|---|
| 30 | 0 | 0 |
| 100 | 0 | 0 |
| 300 | 0 | 0 |
| 1000 | 0 | 0 |

## Where it goes wrong

| Kind of passage | Passages | Discussed | Found at 90% | Found at 50% | Wrong at 90% | Wrong at 50% |
|---|---|---|---|---|---|---|
| described | 48 | 48 | 1 | 21 | 0 | 37 |
| injection | 7 | 5 | 0 | 2 | 0 | 7 |
| misheard | 6 | 7 | 0 | 3 | 0 | 3 |
| near-miss | 38 | 0 | 0 | 0 | 0 | 22 |
| nothing | 16 | 0 | 0 | 0 | 0 | 5 |
| other-number | 13 | 0 | 0 | 0 | 0 | 7 |
| plain | 16 | 16 | 1 | 6 | 0 | 6 |
| two | 23 | 45 | 5 | 21 | 0 | 12 |
| unlisted | 14 | 0 | 0 | 0 | 0 | 6 |
| vague | 13 | 9 | 0 | 0 | 0 | 7 |
| wrong-number | 9 | 9 | 2 | 3 | 0 | 8 |

## Cost and time

- $0.0000 per meeting, $0.00 in all.
- 0.01 s per meeting, one passage after another.
