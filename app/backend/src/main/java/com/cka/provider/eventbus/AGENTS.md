# `com.cka.provider.eventbus` — the event bus

`EventBus`: publish a `PipelineEvent`, subscribe by event type. `RabbitEventBus` (T07) is the
real implementation, and the one the stack runs on. An in-memory implementation exists for
tests only, in [`com.cka.testsupport`](../../../../../../test/java/com/cka/testsupport/AGENTS.md).

| | |
|---|---|
| Exchange | `cka.events`, topic, durable |
| Routing key | `cka.event.<EventSimpleName>`, e.g. `cka.event.ContentCaptured` |
| Parent subscription | binds `cka.event.*`, which matches all six and nothing else |
| Type on the wire | the event's simple name, in the `__TypeId__` header |
| Selected by | `cka.provider.eventbus=rabbitmq` (`CKA_PROVIDER_EVENTBUS`) |

## Conventions specific to this package

- **Subscribing to a type receives its subtypes**, which is how `AuditTrail` catches all six with
  one subscription. In memory that is `Class.isInstance`; here it is the wildcard binding, which
  is why the exchange has to stay a topic.
- **One queue per subscriber, never a shared one.** Sharing one makes it a work queue, and each
  subscriber then sees about half the pipeline.
- **Declare the queue and binding before starting the listener**, or `subscribe()` is racy and
  every test that subscribes then publishes goes intermittently flaky.
- **Type information stays here, not on the records.** `com.cka.core.event` must compile with
  nothing but the JDK on the classpath, so the mapping from event to wire identity lives in
  `RabbitEventBusConfiguration` and is derived from the sealed interface's permitted subclasses —
  a seventh event needs no edit.
- **`DefaultClassMapper` is a bean here on purpose**, not a local inside the converter. Spring
  runs `afterPropertiesSet()` only on something it registers, and that call is what inverts the id
  map into the class-to-name direction publishing needs. As a local the step is skipped in
  silence, fully-qualified Java class names go on the wire, and the consumer rejects them as an
  untrusted package — a failure that surfaces on the far side of the broker, nowhere near its
  cause. The javadoc carries the reason.
- **The `RabbitTemplate` is Boot's, not one declared here.** Auto-configuration applies the
  `MessageConverter` bean to it, and the `spring.rabbitmq.template.*` properties besides, which a
  hand-declared template would silently ignore. It resolves the converter with `getIfUnique()`,
  so keep this package to exactly one `MessageConverter` bean: a second one makes that return
  nothing, and publishing drops back to Java serialisation without a word.

## Gotchas

- **An event published while the backend is down is lost**, as is whatever was waiting or half
  handled: each start makes new queues, and the old ones expire. A meeting lost before its note is written shows as
  unstored, and a person can retry it. T27 makes queues durable, which needs `subscribe` to take a
  subscriber name so a queue can be found again.
- **A lost connection must not leave a subscriber deaf.** `RabbitAdmin` declares the queues again
  on reconnect only because `setRedeclareManualDeclarations` asks it to. Without that the
  listeners stopped for good while publishing worked, so meetings went to nobody. The queue must
  not be exclusive either: when only this end notices the loss, the broker keeps an exclusive
  queue for the old connection and refuses the new one, with the same result.
- **An event a handler has already started is not handled again**, because one that outruns the
  broker's limit would be repeated, and paid for, for ever. Told by the event's own message ID and
  never by the broker's "redelivered" flag, which is also set on events no handler ever saw.
- **One event at a time (`setPrefetchCount(1)`).** The broker closes a channel holding an event
  unacknowledged for 30 minutes. The default hands over 250, so a folder of old meetings waiting
  behind slow summaries reached that and was dropped.
- **An event its handler throws on is dropped, not requeued.** The container's default puts it
  back, and the broker redelivers at once — a failing summarise was retried back to back, a
  paid LLM call each time, for as long as it failed. Recovery is a person's: the meeting stays captured and never stored, and
  `api/UnstoredCapturesController` lists it with a retry. Don't add broker-side retries without
  a limit and a delay.
- **Boot's RabbitMQ health indicator is off**, by way of `management.health.rabbit.enabled:
  false`, so a broker hiccup cannot fail the healthcheck that Compose and T04 read as "is the
  backend up". Bus reachability is `checkHealth()` instead; the reasoning behind that split is in
  [`../AGENTS.md`](../AGENTS.md).
