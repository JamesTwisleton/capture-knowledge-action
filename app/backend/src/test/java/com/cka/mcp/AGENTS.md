# `com.cka.mcp`: tests

`AssistantToolsTest` calls the tools through the official Java client, so the handshake, the schemas and
the answers are all checked. Whether an assistant picks the right tool is T18-4's on-demand run. The key
is tested in [`security`](../security/AGENTS.md).
