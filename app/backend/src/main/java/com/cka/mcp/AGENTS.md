# `com.cka.mcp`: what an assistant can ask CKA, and do

The tools offered at `/mcp` (T18). Spring AI serves the protocol; `AssistantTools` reads, `ActingTools` acts,
`SettingsTools` proposes settings (T25), and [`security`](../security/AGENTS.md) checks the key.

[`docs/mcp-spec.md`](../../../../../../../../docs/mcp-spec.md) is the published specification: every tool, its schemas
and the web API's equal. This package implements its first half. Nothing implements the second, the providers.

- **After changing a tool, write the specification again** and read what changed:
  `./mvnw test -Dtest=McpSpecTest -Dcka.spec.write=true`. The build fails until you do. A new request in the web API needs a
  row in its table by hand, with the tool, or why there is none.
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
  the database, and fails until a new tool is added to it. `ActingToolsTest` has the assistant that obeys a
  planted instruction, and tries every acting tool with every number.
- **Wrap the work in `answer(...)`, or `act(...)` in `ActingTools`.** Spring AI sends an exception's message to the assistant, paths and SQL
  included. A `Refused` passes in the words of its `forAssistants()`.
- **No tool may close a ticket, move a line or switch provider** (T18, 1A). An assistant reads what people said,
  and somebody can say "close everything". A description does not stop that, so the rule is in the services: a
  tool that acts passes `assistant()`, a `Decider`, and they refuse. Never pass a name as text: that means a person
  who is signed in. The refusal carries the address of CKA's page.
- **A tool that acts takes the ID of something CKA proposed**, and never words to post.
- **Settings can only be proposed** (T25). What is proposed changes nothing until an administrator approves it on the
  settings page, and at most five from assistants wait at once. Never add a tool that approves, or one that takes a key:
  a conversation is no place for it. A refusal that names a file has other words for an assistant (`Refused`).
- **Whom an assistant acts for comes from the key**, never from an argument. The key belongs to the laptop
  account, an administrator, so no role is checked here. T26's PR 5 gives each person a sign-in, and must then check
  the role that the web API asks for.
- **Return a record, not a list.** MCP requires a tool's structured result to be an object. A field that can
  be missing is `@Nullable` and left out when it is: clients refuse a `null` the schema does not allow.
- **Names are a contract.** Changing one breaks whatever people have connected.
- **The protocol is `STATELESS`**, so a tool cannot ask the client a question. Spring AI 2.0.x speaks MCP
  up to 2025-11-25; newer clients fall back to it. The 2026-07-28 revision needs Spring AI 2.1 and Boot 4.2.
- **`get_status` never checks a provider itself**, because checking the LLM is a paid call.
