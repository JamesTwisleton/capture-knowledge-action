# `com.cka.config` — wiring tests

What only shows once the stages are assembled: the order they start in, which settings reach them,
and that closing the application stops them. Mock the providers and use `InMemoryEventBus`; a test
of one stage's own behaviour belongs in [`pipeline`](../pipeline/AGENTS.md).
