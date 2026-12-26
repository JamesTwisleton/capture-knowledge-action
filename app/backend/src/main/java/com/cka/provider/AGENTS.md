# `com.cka.provider` — provider interfaces

One sub-package per capability, each holding that capability's interface and, from later
tickets, its implementations (PRD 7.2):

| Package | Interface | Reference implementation (ticket) |
|---|---|---|
| [`capture`](capture/AGENTS.md) | `ContentListener` | `FolderWatcher` over a `MeetingSource`; Google Meet's (T09) |
| [`llm`](llm/AGENTS.md) | `LlmProvider` | LangChain4j (T12) — **landed** |
| [`knowledge`](knowledge/AGENTS.md) | `KnowledgeProvider` | Markdown vault (T06) — **landed** |
| [`decision`](decision/AGENTS.md) | `DecisionProvider` | `QuestionDecisionProvider`, answered by Jev or by an LLM (T08) |
| [`workitem`](workitem/AGENTS.md) | `WorkItemProvider`, `WorkItemMapper` | GitHub Issues (T13) — **landed**, and Jira (T24) |
| [`eventbus`](eventbus/AGENTS.md) | `EventBus` | RabbitMQ (T07) |
| [`audit`](audit/AGENTS.md) | `AuditStore` | SQL (T10, T14) |
| [`prompt`](prompt/AGENTS.md) | `PromptStore` | SQL (T11) |
| [`triage`](triage/AGENTS.md) | none: `TriageStore` is a class | SQL (T15) |

Tests mock these interfaces directly; the fixtures a mock cannot replace live in
[`com.cka.testsupport`](../../../../../test/java/com/cka/testsupport/AGENTS.md).

## Conventions specific to this package

- **Interfaces are named by capability; implementations by vendor.** `KnowledgeProvider` lives in
  `knowledge`; `MarkdownVaultKnowledgeProvider` goes next to it.
- **Every provider interface extends `Provider`**, whose `checkHealth()` is the connection check
  the PRD makes mandatory (7.2, 10). It reports, it does not throw, and **its detail is shown in a
  browser**: never put an exception's message in it, because a vendor's may quote the key.
- **Only `ProviderChecks` calls it**, on a timer. A free check runs every minute. One whose
  `checkIsPaid()` is true runs an hour after it passed, or five minutes after it failed or CKA started.
- **Method shapes are a plain, deterministic API**, taking and returning `core` types. Not shaped
  around MCP tool schemas (`com.cka.mcp` wraps this API), and not around any one vendor's SDK.
- **Providers never touch the bus.** They are called by a [`pipeline`](../pipeline/AGENTS.md)
  stage and return a value; the stage publishes. `EventBus` is the one exception, being the bus.

- **Capture and knowledge providers share a set of tests each** (T24): `CaptureContract` and `KnowledgeContract`,
  in the test tree. A new one extends it, and its fake vendor quotes the key in every error.

## Selecting an implementation

Each implementation declares a `ProviderFactory` bean: the name that chooses it, and how to build it from
the settings (T25). It is always registered, and building it twice with different settings gives two
providers. `LivePipeline` builds the ones the settings name. What it reads must be listed
in `PipelineSettings`, so that a version records it.

```java
@Bean
ProviderFactory<KnowledgeProvider> markdownVault(Clock clock) {
    return new ProviderFactory<>("markdown-vault", settings -> new MarkdownVaultKnowledgeProvider(…));
}
```

- **The capture, LLM, knowledge, decision and work item providers are not beans.** Ask `PipelineProviders`. The
  others are beans with `@ConditionalOnProperty`.
- **Building one fails if a setting is missing, and says which.** That stops CKA from starting. The message
  must never hold a credential's value.
- **A name CKA does not have gives an `UnknownProvider`.** CKA starts, and each meeting fails at that step
  with the names that can be chosen. The message leaves out the name that was set, in case it is a key
  pasted on the wrong line.
- Property `cka.provider.<capability>`, set from the env var `CKA_PROVIDER_<CAPABILITY>` by
  Spring's relaxed binding — add it to [`app/.env.example`](../../../../../../../.env.example) with
  the implementation. A credential is a file instead, in `app/data/secrets/`, named after its property.
- **Provider types stay registrable** (PRD 10): a new type is a new interface. If each pipeline chooses its own,
  add it to `ProviderSet` and `LivePipeline`.
- The stages get wired into Spring in [`com.cka.config`](../config/AGENTS.md) by the same ticket.
  T12 was the first to do it: shipping `LangChain4jLlmProvider` is what gave `SummariseStage` a
  provider to call, so the two landed together. An interface with no implementation yet is simply
  a stage not started, which the log says on boot rather than leaving to be inferred.

## Looking providers up

No stage but Capture holds a provider (T25). Each asks `PipelineProviders` for the event's pipeline when it starts
an event, and uses that `ProviderSet` until the event is finished. `TriageService` does the same for each
request. So providers can change while CKA runs, and two pipelines can differ.

- **Ask once.** Asking again halfway could judge a meeting against one tracker's tickets and comment in another.
- **An event is one step, not the whole meeting.** A meeting summarised before a change is stored after it
  by the new provider. An event given out again after a restart looks again too.
- **Use `ProviderSet.required`**, so that a missing provider fails that event with the setting to change.
- **Capture is the one that runs by itself**, so it is told of a change by `PipelineProviders.onEachChange`: the old
  listener is stopped and the new one started, once the change is saved. Anything else that outlives an event asks
  again. `RecaptureDeletedNotes` asks each time, and only about notes in the store it is given.

## Gotchas

- **`checkHealth()` is not an Actuator `HealthIndicator`, deliberately.** Actuator rolls every
  indicator into `/actuator/health`, which the container healthcheck and T04's connectivity slice
  read as "is the backend up". A revoked GitHub token must show as a provider problem in the front
  end, not mark the whole backend unhealthy and get the container restarted.
