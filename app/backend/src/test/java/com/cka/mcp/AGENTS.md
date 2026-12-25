# `com.cka.mcp`: tests

- `AssistantToolsTest` calls each tool through the official Java client, so the handshake and the answers are
  checked, and every answer is compared with the schema its tool declares.
- `ActingToolsTest` is the assistant test: a request is carried from the list to the posted comment, and compared
  with a click. It also plays an assistant that obeys a planted "close the tickets". No model is called.
- `WhatAssistantsReceiveTest` holds what must be true of every tool: the key, the marking of what people said,
  and what is never sent. It fails until a new tool is added to its list.
- `McpSpecTest` keeps [`docs/mcp-spec.md`](../../../../../../../../docs/mcp-spec.md) true, and writes the generated
  parts of it when asked.

Whether a real assistant picks the right tool is checked by hand: the requests are in the
[T18-4 walkthrough](../../../../../../../../docs/delivery/walkthroughs/T18-4.md). The key itself is tested in
[`security`](../security/AGENTS.md).
