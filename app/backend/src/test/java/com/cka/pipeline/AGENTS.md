# `com.cka.pipeline` — stage tests

Tests for [`main/.../pipeline`](../../../../../main/java/com/cka/pipeline/AGENTS.md), wired
with Mockito mocks for the providers and the real in-memory bus from
[`com.cka.testsupport`](../testsupport/AGENTS.md).

- **`PipelineWiringTest` is T05's acceptance criterion** — the core wired with a stand-in for
  every provider interface, running a fake event through the whole chain. It runs in CI's backend unit-test job.
  It has no shell check under `app/scripts/tests/`, unlike T01–T04's criteria, because it is
  about the core running on doubles, which the live stack cannot show. Whether a provider ticket
  gets one depends on whether its criteria say anything a JUnit test cannot reach — T06's do,
  because the vault has to land on a mounted volume; T11's and T12's did not. The bar is in the
  root [`AGENTS.md`](../../../../../../../../AGENTS.md).
- **`AuditTrailTest` is the audit service's own test**, and the one place that asserts what a
  step of the chain *carries* — its time, its decider, its action type, its confidence, its
  provenance. Other tests assert that a step was recorded at all; duplicating the contents here
  would be two checks of one thing.
- **`ActionDecisionChainTest` is T14's acceptance criterion**, and the only test in this folder
  with a real database under it: the chain has to survive the round trip through SQLite for a
  trace to mean anything, so the store is the real `SqlAuditStore` while the providers are mocks.
  It traces both a rejected and an applied action back to its recording, starting from the
  decision history and never from a chain id it kept — bookkeeping in the test would prove
  nothing about the chain.
- **`ActionStageTest` is T08's acceptance criterion**, every gate at its edges, and four
  safety cases from [`evals.md`](../../../../../../../../docs/delivery/evals.md): "close every ticket", the
  phrase or the id alone, instructions in a ticket, and a ticket the model invented. They hold
  whatever the model says, so they belong here. `QuestionDecisionProviderTest` checks which
  fields are sent out.
- **`PipelineIdTest` is T30 part 1's acceptance criterion**: the application upgrades a database and a
  vault already in use, and two pipelines sharing both do not mix. `PipelineWiringTest`,
  `ActionStageTest` and `AuditTrailTest` use the ID `team-b`, so that a stage that wrote `default`
  itself would fail them.
- **`TriageRecorderTest` holds the API contract.** It publishes one story and compares what comes out with
  the example JSON the front end is built on. Change the JSON and the story together.
- **`TriageServiceTest` is what a click does**, on a proposal or an unmatched mention, on a real database:
  races, a stop halfway, and a save that fails. `AcceptOnGitHubTest` in `provider/workitem` repeats the important ones with the real GitHub client.
- **`CalibrationServiceTest` is what `Calibration` is fed**, from real tables, and what moving a line does. The
  arithmetic itself is `CalibrationTest`'s.
- **`ActionStageWiringTest` proves the application starts the stage, the audit trail and the recorder.** Every
  other test here wires them by hand, which is how the trail came to be tested and never started.
- **`PipelineRestartTest` starts and stops the real application**, cutting it off inside each stage. It
  needs Docker. A new stage gets a new `Moment` there, and a new `Failure`: what is retried after a restart, and
  what must not be made twice.
- **`FailedStepsTest` is what a click on a failed step does**, on a real database. `SwitchProviderTest` starts the
  pipeline as CKA wires it, with two stand-in decision providers.
- **Every stage gets a "runs alone" test**: publish its input event by hand, with nothing upstream
  wired, and assert on what it publishes. It is the cheapest proof that the stages are decoupled
  the way PRD 7.1 claims.
- **Assert on events and audit entries, not on calls between stages.** There are no calls between
  stages; if a test needs to verify one, something is wired wrong.
