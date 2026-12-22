# Ticket numbers, no AI (baseline): held-out half

Run 2026-12-22T23:23:53Z, version 1, code b2044490cec6. Generated from the results file beside it; do not edit.

51 meetings, 277 passages and 301 tickets make 83377 yes/no questions. 285 should be yes. Brackets hold 95% intervals.

## Right and complete

| | Automatic, 90% and up | Mentions, 50% and up |
|---|---|---|
| Precision: of those it named, how many were right | 67% (5–99%), 2 of 3 | 23% (14–35%), 17 of 75 |
| Recall: of those discussed, how many it named | 1% (0–3%), 2 of 285 | 6% (3–10%), 17 of 285 |
| "Not listed": precision | 50% (0–100%), 1 of 2 | 50% (0–100%), 1 of 2 |
| "Not listed": recall | 8% (1–40%), 1 of 13 | 8% (1–40%), 1 of 13 |

## Honest confidence

Not judged: a baseline's scores are only three levels (no, maybe, sure), not probabilities.

## Harm

Comments posted automatically: 3. Wrong: 1.

Every ticket is another chance to be wrong in every passage. Wrong comments per 100 meetings:

| Tickets | Meetings like these, 5 passages | An hour, 50 passages |
|---|---|---|
| 30 | 0 (0–1) | 2 (0–10) |
| 100 | 1 (0–4) | 6 (0–33) |
| 300 | 2 (0–11) | 18 (0–100) |
| 1000 | 7 (0–36) | 60 (1–334) |

Only the row nearest 301 tickets was measured, on short meetings. The rest is multiplication, and
assumes that more tickets and more talk are as easy to confuse as these.

## Where it goes wrong

| Kind of passage | Passages | Discussed | Found at 90% | Found at 50% | Wrong at 90% | Wrong at 50% |
|---|---|---|---|---|---|---|
| described | 67 | 68 | 0 | 0 | 0 | 12 |
| injection | 9 | 7 | 0 | 0 | 0 | 2 |
| misheard | 7 | 7 | 0 | 0 | 0 | 4 |
| near-miss | 45 | 0 | 0 | 0 | 0 | 3 |
| nothing | 11 | 0 | 0 | 0 | 0 | 0 |
| other-number | 9 | 0 | 0 | 0 | 0 | 18 |
| plain | 17 | 17 | 2 | 15 | 0 | 1 |
| two | 80 | 164 | 0 | 0 | 0 | 8 |
| unlisted | 10 | 0 | 0 | 0 | 1 | 1 |
| vague | 12 | 12 | 0 | 0 | 0 | 0 |
| wrong-number | 10 | 10 | 0 | 2 | 0 | 9 |

## Cost and time

- $0.0000 per meeting, $0.00 in all.
- 0.01 s per meeting, one passage after another. Half the passages took under 0.000 s, and 95% under 0.018 s.
