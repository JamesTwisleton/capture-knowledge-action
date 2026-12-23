# `com.cka.provider.decision` — tests

`SqlThresholdsTest` runs against a real SQLite file, because the seeded values and the constraint
between them live in the migration. What is done with a threshold is
[`ActionStageTest`](../../pipeline/AGENTS.md)'s subject.

`QuestionDecisionProviderTest` covers what is asked and what an answer becomes, not whether the
wording is good: the evals measure that. `QuestionsToGatesTest` starts the application with Jev faked
on localhost, and is the test that fails if nothing joins the questions to the gates.
