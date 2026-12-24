# `com.cka.mcp`: what an assistant can ask CKA

The tools offered at `/mcp` (T18). Spring AI serves the protocol; `AssistantTools` holds the tools, and
[`security`](../security/AGENTS.md) checks the key.

- **A tool calls the method a controller calls**, where there is one. Note search has no controller yet, so
  the filter that hides people's own notes is in `AssistantTools`. Move it if REST gets a search.
  `list_failures` keeps the failed meetings that `/api/captures/unstored` leaves to `/api/failed-steps`, and
  names them, until T18-3 covers failed steps.
- **Wrap the work in `answer(...)`.** Spring AI sends an exception's message to the assistant, paths and SQL
  included.
- **No tool may close a ticket.** An assistant reads what people said, and somebody can say "close
  everything". It may approve comments (T18-4); a person closes tickets on CKA's page.
- **`AssistantToolsTest` lists the tools by name**, so adding one means changing that test on purpose.
- **Return a record, not a list.** MCP requires a tool's structured result to be an object.
- **Names are a contract.** Changing one breaks whatever people have connected.
- **The protocol is `STATELESS`**, so a tool cannot ask the client a question. Spring AI 2.0.x speaks MCP
  up to 2025-11-25; newer clients fall back to it. The 2026-07-28 revision needs Spring AI 2.1 and Boot 4.2.
- **A `get_status` tool must not check providers itself**, because checking the LLM is a paid call. Use
  `ProviderChecks.latest()`, as `StatusController` does.
