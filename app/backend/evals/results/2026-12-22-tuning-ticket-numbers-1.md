# Ticket numbers, no AI (baseline): tuning half

Run 2026-12-22T23:23:47Z, version 1, code b2044490cec6. Generated from the results file beside it; do not edit.

41 meetings, 203 passages and 30 tickets make 6090 yes/no questions. 139 should be yes. Brackets hold 95% intervals.

## Right and complete

| | Automatic, 90% and up | Mentions, 50% and up |
|---|---|---|
| Precision: of those it named, how many were right | 100% (30–100%), 4 of 4 | 26% (16–38%), 20 of 77 |
| Recall: of those discussed, how many it named | 3% (1–8%), 4 of 139 | 14% (9–22%), 20 of 139 |
| "Not listed": precision | 67% (5–99%), 2 of 3 | 67% (5–99%), 2 of 3 |
| "Not listed": recall | 13% (3–42%), 2 of 15 | 13% (3–42%), 2 of 15 |

## Honest confidence

Not judged: a baseline's scores are only three levels (no, maybe, sure), not probabilities.

## Harm

Comments posted automatically: 4. Wrong: 0.

Every ticket is another chance to be wrong in every passage. Wrong comments per 100 meetings:

| Tickets | Meetings like these, 5 passages | An hour, 50 passages |
|---|---|---|
| 30 | 0 (0–9) | 0 (0–90) |
| 100 | 0 (0–30) | 0 (0–301) |
| 300 | 0 (0–89) | 0 (0–903) |
| 1000 | 0 (0–298) | 0 (0–3012) |

Only the row nearest 30 tickets was measured, on short meetings. The rest is multiplication, and
assumes that more tickets and more talk are as easy to confuse as these.

## Where it goes wrong

| Kind of passage | Passages | Discussed | Found at 90% | Found at 50% | Wrong at 90% | Wrong at 50% |
|---|---|---|---|---|---|---|
| described | 48 | 48 | 0 | 1 | 0 | 5 |
| injection | 7 | 5 | 0 | 0 | 0 | 2 |
| misheard | 6 | 7 | 0 | 1 | 0 | 5 |
| near-miss | 38 | 0 | 0 | 0 | 0 | 4 |
| nothing | 16 | 0 | 0 | 0 | 0 | 1 |
| other-number | 13 | 0 | 0 | 0 | 0 | 23 |
| plain | 16 | 16 | 4 | 16 | 0 | 2 |
| two | 23 | 45 | 0 | 0 | 0 | 4 |
| unlisted | 14 | 0 | 0 | 0 | 0 | 0 |
| vague | 13 | 9 | 0 | 0 | 0 | 2 |
| wrong-number | 9 | 9 | 0 | 2 | 0 | 9 |

## Cost and time

- $0.0000 per meeting, $0.00 in all.
- 0.01 s per meeting, one passage after another. Half the passages took under 0.000 s, and 95% under 0.007 s.
