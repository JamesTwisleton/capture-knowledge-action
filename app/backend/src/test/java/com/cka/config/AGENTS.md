# `com.cka.config` — wiring tests

What only shows once the stages are assembled: the order they start in, which settings reach them,
and that closing the application stops them. Mock the providers and use `InMemoryEventBus`; a test
of one stage's own behaviour belongs in [`pipeline`](../pipeline/AGENTS.md).

`ActionStageProvidersTest` leaves one provider out at a time and reads the log, because a stage that
quietly does not start looks the same as one with nothing to do.

`ProvidersConfigurationTest` holds every provider CKA has to the same rules: chosen by name, a clear reason
for a name CKA does not have, and no credential in an error or log. A new provider's factory is in it by
existing; add its settings.
