# Documentation (`docs/`)

All documentation lives here: the product requirements and the engineering notes.

- [`prd/`](prd/) — the PRD from Section 7 onward, plus the [ticket breakdown](prd/mvp-tickets.md),
  the [demo script](prd/demo-script.md) and the [changelog](prd/changelog.md). Sections 1–6 are
  the repository [`README.md`](../README.md).
- [`mcp-spec.md`](mcp-spec.md) — what an AI assistant finds in CKA, and what an MCP server needs to be a provider. A test,
  `McpSpecTest`, writes its schemas and compares its table.
- [`delivery/`](delivery/) — how it gets built: the agent [playbook](delivery/playbook.md), the
  [roadmap](delivery/roadmap.md), and a brief and a walkthrough per ticket.
- [`setup.md`](setup.md) — the setup guide, for somebody who has never seen CKA. Bold there means words CKA itself shows,
  and `SetupGuideTest` fails when CKA no longer shows them.
- [`landscape.md`](landscape.md) — CKA beside what a business could use instead. Vendor facts, so re-read
  the linked pages before relying on it.
- [`docker-environment.md`](docker-environment.md) — the local Compose environment: running it,
  debugging it, and why it is shaped that way.
- [`metrics.md`](metrics.md) — what an operator can watch, who may read it, and which alerts to set.
- [`production-environment.md`](production-environment.md) — running CKA for an organisation, on one
  machine.

**Not to be confused with `site/`**, which is the published GitHub Pages site — the landing page
and the interactive prototype. Nothing here is served to the public.

## Writing here

- Link to the README and the PRD rather than restating them; duplicated prose goes stale in one
  place and not the other.
- Document the *why*. The how is readable from the compose file; the reasoning is not.
- Keep ports and commands honest — change `app/docker-compose.yml` and change them here in the
  same commit. `./app/scripts/verify-acceptance.sh` will catch you if you forget.
- Editing anything under `prd/` means a version bump; see the rules in [`AGENTS.md`](../AGENTS.md).
