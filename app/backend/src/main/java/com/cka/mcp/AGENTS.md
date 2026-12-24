# `com.cka.mcp`: what an assistant can ask CKA

The tools offered at `/mcp` (T18). Spring AI serves the protocol; `AssistantTools` holds the tools, and
[`security`](../security/AGENTS.md) checks the key.

| Tool | Reads | The web API's equal |
|---|---|---|
| `list_items_to_review`, `get_review_item` | `TriageService` | `GET /api/actions` |
| `list_unmatched_mentions` | `TriageStore` | `GET /api/unmatched-mentions` |
| `get_decision_history`, `read_meeting_note` | `Meetings` | `GET /api/meetings/{chainId}/chain` and `/note` |
| `search_meeting_notes` | `CapturedItems`, the note store, `TriageStore` | none |
| `list_failures` | `FailedSteps`, `TriageService`, `Meetings` | `GET /api/failed-steps`, `/api/actions`, `/api/captures/unstored` |
| `get_status` | `ProviderChecks.latest()`, `FolderWatcher` | `GET /api/status` |

- **A tool calls the method a controller calls**, where there is one. If the logic is in the controller, move
  it to a service first, as `Meetings` was. Note search has no controller, so the filter that hides people's
  own notes is in `AssistantTools`. Move it if REST gets a search.
- **What a person said or typed goes in a field whose name starts with `quoted`**, titles included, and the
  tool's description ends with `QUOTED`. The name is the mark, so speech that imitates CKA stays inside it.
- **An assistant gets less than a viewer.** CKA adds no error text, path, address or person's name: it goes to
  the company that runs the assistant, and an error can hold anything. A tool says that something failed, and
  the web API says why. Give a record its own fields; never return one of the API's. A note is the exception: it
  is sent as written, with its link to the recording.
- **A new `AuditStep` does not compile until `fitToSend` lists it.** If its detail can hold an error, the error
  must come last, after `": "`, as `AuditTrail` words it now.
  `reasonsAreCutOff` fails if that wording changes.
- **`WhatAssistantsReceiveTest` calls every tool** with hostile speech, secrets and another pipeline's data in
  the database, and fails until a new tool is added to it. T18-4's tools change things, so its
  `nothingChanges` must then keep to those that only read.
- **Wrap the work in `answer(...)`.** Spring AI sends an exception's message to the assistant, paths and SQL
  included. Only `Refused` passes, so a tool that can cause another refusal must check what that one says.
- **No tool may close a ticket.** An assistant reads what people said, and somebody can say "close
  everything". It may approve comments (T18-4); a person closes tickets on CKA's page.
- **Return a record, not a list.** MCP requires a tool's structured result to be an object. A field that can
  be missing is `@Nullable` and left out when it is: clients refuse a `null` the schema does not allow.
- **Names are a contract.** Changing one breaks whatever people have connected.
- **The protocol is `STATELESS`**, so a tool cannot ask the client a question. Spring AI 2.0.x speaks MCP
  up to 2025-11-25; newer clients fall back to it. The 2026-07-28 revision needs Spring AI 2.1 and Boot 4.2.
- **`get_status` never checks a provider itself**, because checking the LLM is a paid call.
