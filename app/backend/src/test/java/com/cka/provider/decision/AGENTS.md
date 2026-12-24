# `com.cka.provider.decision` — tests

`SqlThresholdsTest` runs against a real SQLite file, because the seeded values and the constraint
between them live in the migration. What is done with a threshold is
[`ActionStageTest`](../../pipeline/AGENTS.md)'s subject.
