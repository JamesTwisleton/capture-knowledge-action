# `com.cka.provider.eventbus` — the event bus

`EventBus`: publish a `PipelineEvent`, subscribe by event type. `RabbitEventBus` (T07) is the
real implementation, and the one the stack runs on. An in-memory implementation exists for
tests only, in [`com.cka.testsupport`](../../../../../../test/java/com/cka/testsupport/AGENTS.md).

| | |
|---|---|
| Exchange | `cka.events`, topic, durable |
| Routing key | `cka.event.<EventSimpleName>`, e.g. `cka.event.ContentCaptured` |
| Parent subscription | binds `cka.event.*`, which matches all six and nothing else |
| A subscriber's queue | `cka.subscriber.<name>`, quorum, kept across restarts |
| Failed events | `failed_event` in the database, until a person retries or dismisses one. `cka.failed` is what they pass through, and keeps them 14 days if CKA cannot |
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
- **A name is permanent, and so are its queue's settings.** Rename a subscriber and the old queue
  stays bound, filling with events nobody reads, until someone deletes it. The broker also refuses
  to redeclare a queue with different settings, so changing them stops the backend starting.
- **A subscriber that is switched off keeps its queue.** Set `CKA_PROVIDER_LLM=none` after running
  with it on, and meetings collect until it is on again, when they are all handled. Delete the queue
  if that is not wanted.
- **An event can wait through an upgrade**, so the new version must still read what the old one wrote.
  A required field added to an event sends every waiting one to `cka.failed`.
- **A failed event is not retried by itself.** The bus saves it in `failed_event` with the reason, then sets it
  aside in `cka.failed` with its body unchanged, and the broker's `x-first-death-queue` header saying whose
  it was. `FailedQueueReader` empties that queue into the same table, and adds what is not there already:
  one RabbitMQ gave up on, or one CKA was stopped before it could save. Those have no reason.
- **The queue's message is acknowledged after its row is saved, and put back whatever goes wrong before that.** So
  it is in one of the two places at every moment.
- **A row outlives its retry** (`DONE`, `DISMISSED`), without the event. That is how a message that arrives
  again is recognised.
- **An event given out again after it failed takes its own row back**, and hands on what it had made. If a person
  was quicker, it does nothing.
- **Starts are counted in the database (`StartedEvents`), not by the broker**, so an event cut off by a
  restart is repeated once. The broker's delivery count and its "redelivered" flag also cover events sent to a
  connection that had died, and with a limit of one those were set aside with nobody having seen them.
- **A summary and a note are announced under an ID made from their chain**, not a random one. When nobody can tell
  whether an announcement arrived, it is repeated, and each subscriber that finished it (`started_event.finished`)
  ignores the copy. That works because a chain has one summary and one note, and a meeting captured again gets a new chain.
- **An event with no message ID is always handled**, so only RabbitMQ's limit of 20 deliveries stops it
  repeating. CKA gives every event an ID; one published by hand in RabbitMQ's console has none.
- **Do not move a message from `cka.failed` back by hand.** Under its old ID it gets at most one more start, and
  none if it was cut off twice. Retry it from the list.
- **An event waits while the database cannot be written.** It is put back every few seconds, not
  failed. RabbitMQ's limit of 20 does not count these: one was put back 71
  times and then handled.
- **`publish` throws `UnconfirmedException` if the broker has not confirmed within ten seconds.** The
  event may still have arrived, so publishing it again can repeat paid work. Any other exception
  means it was not sent.
- **Publishing has its own connection** (`setUsePublisherConnection`). A broker low on disk stops
  reading a connection that publishes, and on a shared one that held back "handled" answers too.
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

- **A queue killed moments after it is first created is gone.** The broker writes it
  to its index slightly late. It happens once in a queue's life, not once per event.
- **A lost connection must not leave a subscriber deaf.** `RabbitAdmin` declares the queues again
  on reconnect only because `setRedeclareManualDeclarations` asks it to, which matters when the
  broker comes back empty. The queue must
  not be exclusive either: when only this end notices the loss, the broker keeps an exclusive
  queue for the old connection and refuses the new one, with the same result.
- **One run of the application handles an event once.** If the connection is lost, or a handler takes over
  30 minutes, its answer is lost too, and the broker gives the event out again afterwards. The bus
  remembers what it has handled. Without that, a meeting that is slow to judge was judged twice, and
  paid for twice. It does not remember failures: the handler may have failed only because the broker was
  away, so that event gets its second start.
- **A handler's exception is always wrapped.** Spring ends the process when a handler throws an `Error`,
  and the event, still waiting, would end the next one too.
- **Subscribers stop before the connection closes**, all at once, with five seconds to finish (none, if
  the connection was already lost). Spring's
  own order closed the connection first, so a note just written could not be announced and was written
  again. A handler that fails during a shutdown was most likely interrupted, so its event is repeated
  and not set aside.
- **Don't add broker-side retries without a limit and a delay.** The broker redelivers at once, and a
  failing summarise was once retried back to back, a paid LLM call each time.
- **Boot's RabbitMQ health indicator is off**, by way of `management.health.rabbit.enabled:
  false`, so a broker hiccup cannot fail the healthcheck that Compose and T04 read as "is the
  backend up". Bus reachability is `checkHealth()` instead; the reasoning behind that split is in
  [`../AGENTS.md`](../AGENTS.md).
- **A step of a deleted meeting is not kept when it fails.** `FailedEvents.add` checks in the same statement, because
  the copy may still be in `cka.failed` when the meeting is deleted.
