# `com.cka.config` — tests

`ActionStageProvidersTest` builds `PipelineConfiguration` with one provider missing at a time and
reads the log, because a stage that quietly does not start looks the same as one with nothing to do.
That the stage does start is `ActionStageWiringTest`'s subject, in
[`pipeline`](../pipeline/AGENTS.md).
