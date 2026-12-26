# `com.cka.config` — where the application is assembled

Spring wiring that is about *which* implementation and *when* it starts, not about how any one
of them works. Vendor-specific beans stay beside their provider — `RabbitEventBusConfiguration`
in `provider/eventbus`, `LangChain4jConfiguration` in `provider/llm` — because that is a
detail of one implementation, while this package is the composition of the whole.

| | |
|---|---|
| `LivePipeline` | The one pipeline's settings and the providers built from them, and the one way to change them (T25) |
| `ConfigurationVersions` | Every version of a pipeline's settings, in the database (T25) |
| `ConfigurationProposals` | Proposing other settings, and a person approving them: checked, then used (T25) |
| `PipelineConfiguration` | Builds the audit trail, the pipeline stages and the reconciler and starts them |
| `TriageConfiguration` | Builds the triage and calibration services, and fails what the last stop interrupted before the web server starts |
| `CapturedItemsConfiguration` | The one pipeline's capture record (T30) |
| `MeasuredEventBus`, `OperatorMetrics` | What an operator watches (T27): [`docs/metrics.md`](../../../../../../../../docs/metrics.md) lists every metric |
| `ClockConfiguration` | The one clock the application reads time from, in UTC (T06) |
| `AllowedHostsConfiguration` | The names CKA answers to; a request for any other is refused (T26) |

## Conventions specific to this package

- **The running pipeline's ID is `PipelineConfiguration.PIPELINE_ID`.** The application's own messages
  do not mention it while there is one pipeline.
- **A new pipeline setting goes in `PipelineSettings`**, under `PLAIN` or `SECRET`, or no version records it. A
  provider that reads one that is missing fails. Never read one with `@Value`: it would not change while CKA runs.
  How often deleted notes are looked for, and whether, still are: those two cannot be proposed.
- **`ConfigurationProposals.ALLOWED` is what may be proposed, and a new setting is not in it by itself.** Never add an
  address or a secret: CKA would send a key it holds to a server that somebody else chose.
- **`approve` takes a person's name and not a `Decider`**, so that no assistant tool can call it by mistake.
- **Stages are constructed here, not annotated there.** `com.cka.pipeline` classes carry no
  Spring annotations at all, which is what lets `PipelineWiringTest` assemble the entire chain
  from mocks with no container. Adding `@Component` to a stage would take that away for nothing.
- **Start on `ApplicationReadyEvent`, not during bean creation.** Subscribing while the context
  is still being built means the broker can deliver an event into a half-built object graph, and
  the first symptom would be a failure in whatever that event reached — nowhere near here.
- **Resolve optional providers with `ObjectProvider`, never `@ConditionalOnBean`.** That
  annotation is evaluated while configuration classes are processed, so its answer depends on
  whether the bean it asks about happens to have been registered yet; Spring's own documentation
  limits it to auto-configuration for that reason. Both this package and the providers are found
  by scanning, so the ordering is not ours to rely on. Ask once every bean definition exists and
  the question has one answer — an `ObjectProvider` read inside a listener does that, and so does
  a plain `Optional` parameter. What matters is only that it is not asked while configuration
  classes are still being processed, which is where a stage wired by scan order comes from.
- **A provider that is absent is a stage that does not start, and the log says so.** Running with
  `CKA_PROVIDER_LLM=none` is supported — the capture and knowledge halves work without it — so
  the absence is reported at `INFO` rather than treated as a misconfiguration.
- **Last stage first, and Capture last.** Capture hands meetings on as soon as it starts, and an
  event nobody has ever subscribed to is lost.
- **Stages start independently of each other.** Each needs the bus and its own provider: a vault
  with no LLM configured still stores whatever reaches the bus. That is what lets half a pipeline
  be run and demonstrated, and it is why the absent-provider message names one stage rather than
  refusing to start any.
- **The audit trail starts first**, so that what the stages publish is recorded. With
  `cka.provider.audit=none` the other stages still run, unrecorded. The Action stage
  needs an audit store as well as its two providers, and the log names whichever is missing.
- **The bus is the one shared requirement**, so it is reported once rather than per stage. With
  no bus there is nothing for any stage to subscribe to, and saying that three times tells a
  reader nothing the first line did not.

## Metrics

- **A label holds one of a few fixed words**: a step, a connection, an event type, a vendor, a kind of error. Never
  a title, a name, a ticket, a message or a model's name. `MetricsTest` searches everything published for a word that is
  in all of a meeting's parts.
- **A new step is timed without doing anything**, because it subscribes through `MeasuredEventBus`.
- **Providers count through Micrometer's `Metrics`**, its global registry, which Spring Boot joins to its own. They are
  built by name and are not beans, so nothing could inject one.
- **Nothing slow is asked when the metrics are read.** `OperatorMetrics` asks the broker on a timer.

## Gotchas

- **One exception to "a provider being down must not take the backend down":** a failed
  `subscribe()` at startup. Nothing calls it again, so a caught failure leaves a stage that
  never subscribed — the backend would run healthy and silently drop every recording. Compose already
  orders startup behind the broker's healthcheck, so failing lets it restart until the broker
  answers. See [`../pipeline/AGENTS.md`](../pipeline/AGENTS.md).
