# `com.cka.mcp`: tests

- `AssistantToolsTest` calls each tool through the official Java client, so the handshake and the answers are
  checked, and every answer is compared with the schema its tool declares.
- `WhatAssistantsReceiveTest` holds what must be true of every tool: the key, the marking of what people said,
  and what is never sent. It fails until a new tool is added to its list.

Whether an assistant picks the right tool is T18-4's on-demand run. The key itself is tested in
[`security`](../security/AGENTS.md).
